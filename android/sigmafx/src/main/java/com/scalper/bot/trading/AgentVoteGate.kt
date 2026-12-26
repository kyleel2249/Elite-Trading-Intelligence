package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.data.Kline
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.OrderBook
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditStage
import com.scalper.bot.history.DecisionAudit
import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.strategy.Series
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** The enforcement choice and the recorded votes, kept on the phone. */
object AgentVoteStore {
    private const val KEEP = 200
    private var prefs: SharedPreferences? = null

    var records by mutableStateOf<List<VoteRecord>>(emptyList())
        private set
    private var mode by mutableStateOf(VoteEnforcement.ADVISORY)

    var enforcement: VoteEnforcement
        get() = mode
        set(v) { mode = v; prefs?.edit()?.putString("enforcement", v.name)?.apply() }

    private var weightingMode by mutableStateOf(VoteWeighting.TRACK_RECORD)

    /** Track-record weighting can only refuse more than the count rule; with no scored history it changes nothing. */
    var weighting: VoteWeighting
        get() = weightingMode
        set(v) { weightingMode = v; prefs?.edit()?.putString("weighting", v.name)?.apply() }

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_agent_votes", Context.MODE_PRIVATE)
        prefs = p
        mode = when (p.getString("enforcement", null)) {
            "LIVE_ONLY" -> VoteEnforcement.LIVE_ONLY
            else -> VoteEnforcement.ADVISORY
        }
        weightingMode = VoteWeighting.values().firstOrNull { it.name == p.getString("weighting", null) } ?: VoteWeighting.TRACK_RECORD
        val loadedRecords = VoteCodec.decode(p.getString("records", null))
        records = loadedRecords.filter { it.live }
        if (records.size != loadedRecords.size) {
            p.edit().putString("records", VoteCodec.encode(records)).apply()
        }
    }

    /** Adds [record] and scores older votes of the same market against the candles just read. */
    @Synchronized
    fun add(record: VoteRecord, series: Series?) {
        val scored = if (series == null) records else VoteScorecard.resolve(records, record.symbol, record.interval, series)
        records = (scored + record).takeLast(KEEP)
        prefs?.edit()?.putString("records", VoteCodec.encode(records))?.apply()
    }
}

/** Gathers fresh market data for one proposed order, polls the agents and records the result. */
object AgentVoteGate {
    private const val CANDLES = 300
    private const val MIN_CANDLES = 120
    private const val TIMEOUT_MS = 15_000L

    /** The timeframe the proposing strategy trades on. */
    internal fun interval(strategyId: String?): String {
        val id = strategyId.orEmpty()
        val dept = if (id.startsWith("DEPT:")) DeptTradeCodec.parseStrategyId(id)?.first else null
        return when {
            dept != null -> dept.interval
            id.startsWith("FOREX:SCALP") -> "1m"
            id.startsWith("FXBR:") || DayStyle.owns(id) -> "15m"
            else -> "5m"
        }
    }

    internal fun barMs(interval: String): Long {
        val n = interval.dropLast(1).toLong()
        return n * when (interval.last()) { 'm' -> 60_000L; 'h' -> 3_600_000L; else -> 86_400_000L }
    }

    /** Closed candles only. Null when the feed is too short or stale to judge. */
    internal fun usable(bars: List<Kline>, barMs: Long, nowMs: Long): List<Kline>? {
        val closed = bars.sortedBy { it.t }.filter { it.t + barMs <= nowMs }
        if (closed.size < MIN_CANDLES || nowMs - (closed.last().t + barMs) > 2 * barMs + 60_000L) return null
        return closed
    }

    private class Gathered(val series: Series, val flow: OrderFlowSnapshot?, val quote: QuoteEvidence)

    private suspend fun gather(intent: OrderIntent, interval: String): Gathered? {
        val symbol = intent.symbol
        val cfd = ForexMarketUniverse.isBitgetForexCfd(symbol)
        val forexFeed = ForexMarketUniverse.isForexStrategyPair(symbol) && !ForexMarketUniverse.isBitgetForexPerpetual(symbol)
        val raw = if (forexFeed) MarketRepository.forexKlines(symbol, interval, CANDLES)
            else MarketRepository.klines(symbol, ExchangePolicy.LABEL, interval, CANDLES)
        val bars = usable(raw, barMs(interval), System.currentTimeMillis()) ?: return null
        if (forexFeed) return Gathered(Series.from(bars), null, QuoteEvidence(null, serverQuoted = cfd))
        val book: OrderBook? = MarketRepository.orderBook(symbol, ExchangePolicy.LABEL)
        val now = System.currentTimeMillis()
        OrderFlowHub.onPolledTrades(symbol, MarketRepository.recentTrades(symbol, ExchangePolicy.LABEL), now, book)
        val price = MarketRepository.lastPrice(symbol, ExchangePolicy.LABEL)
        return Gathered(Series.from(bars), OrderFlowHub.snapshot(symbol, now),
            QuoteEvidence(price, book?.bids?.maxOfOrNull { it.price }, book?.asks?.minOfOrNull { it.price }))
    }

    /** Why the order is stopped by the vote, or null. Every vote is audited and stored whether or not it can stop orders. */
    suspend fun review(intent: OrderIntent, strategyId: String?, mode: String): String? {
        val live = mode == TradingModeStore.LIVE
        val id = strategyId ?: "unnamed strategy"
        val side = when (intent.side.uppercase()) { "LONG", "BUY" -> 1; "SHORT", "SELL" -> -1; else -> 0 }
        val interval = interval(strategyId)
        var series: Series? = null
        val tally = try {
            withTimeoutOrNull(TIMEOUT_MS) {
                val g = gather(intent, interval) ?: return@withTimeoutOrNull VoteCount.noData("no fresh $interval candles for ${intent.symbol}")
                series = g.series
                VoteTrackRecord.apply(VoteCount.tally(side, VotingAgents.poll(MarketEvidence(g.series, g.flow), g.quote, intent.slPercent)),
                    side, AgentVoteStore.records, AgentVoteStore.weighting)
            } ?: VoteCount.noData("market data did not arrive within ${TIMEOUT_MS / 1000}s")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VoteCount.noData("market data failed: ${e.message ?: e.javaClass.simpleName}")
        }
        val stopped = !tally.passed && AgentVoteStore.enforcement.blocks(live) && !EntryPolicy.bypass("Independent agent vote")
        val s = series
        AgentVoteStore.add(
            VoteRecord(System.currentTimeMillis(), intent.symbol, interval, s?.let { it.t[it.size - 1] } ?: 0L,
                s?.let { it.c[it.size - 1] } ?: 0.0, side, live, id, tally.outcome, stopped, tally.reason, tally.ballots),
            s
        )
        val outcome = when (tally.outcome) {
            VoteOutcome.APPROVED -> AuditOutcome.PASSED
            VoteOutcome.REJECTED -> AuditOutcome.REJECTED
            VoteOutcome.NO_DATA -> AuditOutcome.TECHNICAL_FAILURE
        }
        val effect = if (tally.passed) "" else if (stopped) " Order stopped." else " Recorded only; the order continues."
        Audit.note(intent.symbol, "Independent agent vote", outcome, "${intent.side} by $id: ${tally.reason}.$effect",
            AuditStage.GATE, mode, tally.ballots.map { AuditCondition(it.agent, it.gate ?: (it.direction == side), it.evidence) },
            DecisionAudit.flowFor(intent.symbol))
        return if (stopped) "Independent agent vote refused the order: ${tally.reason}" else null
    }
}
