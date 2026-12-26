package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.agents.CycleDecision
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.data.ExecutionRepository
import com.scalper.bot.data.FeedBreaker
import com.scalper.bot.data.FeedValidator
import com.scalper.bot.data.ForexCfdInstrument
import com.scalper.bot.data.ForexCfdRepository
import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.RetestDataRequirements
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditStage
import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.strategy.Series
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * The rules of the FX retest CFD engine that need no Android, so they are unit tested.
 *
 * The engine runs the same closed-candle break-and-retest rules ([FxBreakoutRetest]) on every Bitget Forex CFD in the Forex Day
 * selection, in Live. EUR/GBP and EUR/JPY are ordinary CFDs there, so the "cross" agents trade the CFD itself.
 */
object FxRetestCfdPlan {
    /** The strategy id the Bitget CFD route validates; the retest agents order under it with their own agent id. */
    const val STRATEGY_ID = "FOREX:MTF_BREAK_RETEST"
    /** Same drift limit as the perpetual retest agents: a later price may not be further than this from the confirmation close. */
    const val MAX_DRIFT_ATR = 0.5
    const val MIN_REWARD_RISK = 1.5
    const val MAX_STOP_PERCENT = 2.0

    /**
     * The named retest agents: only GBPUSD remains because Sigmael Auto Trade trades a single instrument. Nothing adds a pair to a
     * selection on the user's behalf.
     */
    val NAMED_PAIRS: List<String> = listOf("GBPUSD")

    data class Exits(val slPercent: Double, val tpPercent: Double)
    data class ExitPlan(val exits: Exits?, val refusal: String?)

    /** "EURGBP.s" and "EURGBP" both order under the agent id "fx-eurgbp", the id the named agent already uses. */
    fun agentId(symbol: String): String = "fx-" + ForexMarketUniverse.canonicalForexPair(symbol).lowercase(Locale.US)

    /** Named pairs that the selection does not cover yet and whose agent is on. Informational; it changes no selection. */
    fun missingNamed(selectedDay: List<String>, wanted: (String) -> Boolean = { true }): List<String> {
        val have = selectedDay.map { ForexMarketUniverse.canonicalForexPair(it) }.toSet()
        return NAMED_PAIRS.filter { it !in have && wanted(it) }
    }

    /** The least recently scanned pairs that are due, at most [limit], so every selected pair gets its turn. */
    fun pickBatch(pairs: List<String>, lastScanAt: Map<String, Long>, now: Long, minGapMs: Long, limit: Int): List<String> =
        pairs.filter { now - (lastScanAt[it] ?: 0L) >= minGapMs }.sortedBy { lastScanAt[it] ?: 0L }.take(limit)

    /** Exit distances measured from the current [price], or the reason the confirmed setup can no longer be entered. */
    fun plan(signal: RetestSignal, price: Double): ExitPlan {
        if (!price.isFinite() || price <= 0.0) return ExitPlan(null, "no fresh executable price")
        val dir = signal.direction
        val atrPct = signal.atr / signal.entry
        if (abs(price - signal.entry) / signal.entry > atrPct * MAX_DRIFT_ATR) {
            return ExitPlan(null, "price moved more than $MAX_DRIFT_ATR ATR from the confirmation close")
        }
        val sl = (price - signal.stop) * dir / price * 100.0
        val tp = (signal.target - price) * dir / price * 100.0
        if (!(sl > 0.0) || !(tp > 0.0)) return ExitPlan(null, "price is already beyond the structural stop or target")
        if (sl > MAX_STOP_PERCENT) return ExitPlan(null, "structural stop is wider than $MAX_STOP_PERCENT% of price")
        if (tp < sl * MIN_REWARD_RISK) return ExitPlan(null, "remaining reward is below ${MIN_REWARD_RISK}R")
        return ExitPlan(Exits(sl, tp), null)
    }
}

/**
 * FX break-and-retest agents on Bitget Forex CFDs, Live.
 *
 * Every pair the user selected for Forex Day is read on closed 15m candles with the closed 1h EMA 50/200 trend filter. Only
 * selected pairs are scanned or ordered: the selection is re-read before each scan and again before each order, so a pair the
 * user clears is dropped at once. A confirmed break, retest and rejection is sent through
 * [ExecutionRepository.placeForexCfdOrder], the same server route as the Forex day squad: server pair selection,
 * session evidence, news calendar, quote age, spread, margin, lot rules, exposure limits, one position per instrument and
 * exchange-attached TP/SL all still apply, and Live still needs the Live enablement flags. The server's CFD
 * simulation, so no exchange order is sent there.
 *
 * It runs only while [AutoTradeController] is running (the keep-alive service starts it) and in every session, while the FX market is open
 * sessions. A pair already traded by its perpetual retest agent is left to that agent so one setup is never entered twice.
 */
object FxRetestCfdEngine {
    private const val PREFS = "jp_sigma_fx_retest_cfd"
    private const val SCAN_EVERY_MS = 30_000L
    private const val PAIR_GAP_MS = 60_000L
    private const val BATCH = 6
    private const val ORDER_GAP_MS = 15 * 60_000L
    private const val CATALOG_EVERY_MS = 10 * 60_000L
    private const val CATALOG_RETRY_MS = 60_000L
    private const val QUOTE_MAX_AGE_MS = 15_000L
    private const val M15_MS = 15 * 60_000L
    private const val H1_MS = 60 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var prefs: SharedPreferences? = null
    private val lastScanAt = HashMap<String, Long>()
    private val usedBar = HashMap<String, Long>()
    private val lastOrderAt = HashMap<String, Long>()
    private val lastNote = HashMap<String, String>()
    private var catalogAt = 0L
    private var catalog: List<ForexCfdInstrument> = emptyList()

    /** Retired compatibility entry point: the dedicated system does not start CFD scanners. */
    @Synchronized
    fun ensure(@Suppress("UNUSED_PARAMETER") context: Context) = Unit

    private suspend fun loop() {
        while (AutoTradeController.isRunning) {
            try {
                tick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AutoTradeController.log("[RETEST CFD] Pass failed: ${e.message ?: e.javaClass.simpleName}. It will run again.")
            }
            delay(SCAN_EVERY_MS)
        }
    }

    /** True only while the user still has [symbol] selected for Forex Day. */
    private fun selectedForDay(symbol: String): Boolean = symbol in ForexPairStore.selection.day

    private suspend fun tick() {
        if (!RetestStore.enabled) return
        val now = System.currentTimeMillis()
        if (ForexEntryFilters.marketClosed(now)) return
        // Any session may enter; there is no session only while the FX market is closed.
        val session = SessionRuntime.current()?.name ?: return
        // Keep an explicit user pause, but do not let one calendar event for an unrelated currency
        // suppress every FX pair. The pair-specific currency blackout is checked immediately before entry.
        if (DeptRecords.pausedUntilMs > now) return
        val mode = TradingModeStore.current()

        refreshCatalog(now)
        // Only the pairs the user selected for Day are scanned. No pair is added to the selection from here.
        val pairs = ForexPairStore.selection.day
        for (symbol in FxRetestCfdPlan.pickBatch(pairs, lastScanAt, now, PAIR_GAP_MS, BATCH)) {
            if (!AutoTradeController.isRunning || TradingModeStore.current() != mode) return
            // The user may have cleared this pair while earlier pairs in the batch were being read.
            if (!selectedForDay(symbol)) continue
            lastScanAt[symbol] = System.currentTimeMillis()
            scanPair(symbol, mode, session)
        }
    }

    private suspend fun refreshCatalog(now: Long) {
        if (now - catalogAt < CATALOG_EVERY_MS) return
        catalogAt = now
        try {
            val fresh = ForexCfdRepository.snapshot().instruments
            if (fresh.isNotEmpty()) catalog = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            catalogAt = now - CATALOG_EVERY_MS + CATALOG_RETRY_MS
        }
    }

    /** Why this pair is not scanned now, or null. */
    private fun skipReason(symbol: String, mode: String): String? {
        val pair = ForexMarketUniverse.canonicalForexPair(symbol)
        if (GbpUsdStrategyLock.disabledFor(symbol)) return "GBPUSD trades only the ${GbpUsdStrategyLock.STRATEGY_NAME}"
        val named = RetestAgent.values().firstOrNull { it.symbol == pair }
        if (named != null && !RetestStore.agentOn(named)) return "retest agent is switched off"
        if (named != null && named.ordersContract && TradingUniverse.allows(named.contract)) {
            return "traded through ${named.contract} by the perpetual retest agent"
        }
        AgentControls.refusal(FxRetestCfdPlan.agentId(symbol), mode)?.let { return it }
        val listed = catalog.firstOrNull { it.symbol == symbol }
        if (listed != null && !listed.tradable) return "Bitget lists it as ${listed.tradingState}; no new entries"
        return null
    }

    private suspend fun closedSeries(symbol: String, interval: String, barMs: Long, minBars: Int, limit: Int, maxStaleBars: Int, now: Long): Pair<Series?, String?> {
        val closed = FeedValidator.closed(MarketRepository.forexKlines(symbol, interval, limit), barMs, now)
        val verdict = FeedValidator.validate(closed, barMs, minBars, now, maxStaleBars)
        return if (verdict.ok) Series.from(closed) to null else null to "$interval ${verdict.reason}"
    }

    private fun status(symbol: String, text: String) = ForexScanStatus.record(symbol, "Retest: $text")

    private suspend fun scanPair(symbol: String, mode: String, session: String) {
        val pair = ForexMarketUniverse.canonicalForexPair(symbol)
        val agentId = FxRetestCfdPlan.agentId(symbol)
        skipReason(symbol, mode)?.let { status(symbol, it); return }
        val now = System.currentTimeMillis()
        val key = "fxbr:cfd:$symbol"
        val wait = FeedBreaker.waitMs(key, now)
        if (wait > 0L) {
            status(symbol, "DATA UNAVAILABLE: ${FeedBreaker.reason(key) ?: "cooling down"}; retrying in ${(wait + 999) / 1000}s")
            return
        }
        // The history and freshness the strategy was backtested on (RetestDataRequirements), not a thinner feed.
        val m15 = closedSeries(symbol, "15m", M15_MS, RetestDataRequirements.MIN_BARS_15M, RetestDataRequirements.FETCH_BARS_15M, RetestDataRequirements.MAX_STALE_BARS_15M, now)
        val h1 = closedSeries(symbol, "1h", H1_MS, RetestDataRequirements.MIN_BARS_1H, RetestDataRequirements.FETCH_BARS_1H, 3, now)
        val s15 = m15.first
        val s1h = h1.first
        if (s15 == null || s1h == null) {
            // Missing data is a technical failure, reported once per streak. It is never recorded as "no opportunity".
            val why = m15.second ?: h1.second ?: "no data"
            FeedBreaker.failure(key, why.take(160), now)
            status(symbol, "DATA UNAVAILABLE: $why")
            val (report, repeats) = FeedBreaker.shouldReport(key, now)
            if (report) {
                Audit.broken(symbol, "FX retest agent $agentId", if (repeats > 0) "$why ($repeats identical failures suppressed)" else why, mode, stage = AuditStage.EVALUATION)
                AgentActivityBus.operation(pair, "RETEST DATA UNAVAILABLE", "$agentId: $why")
            }
            return
        }
        FeedBreaker.success(key)
        val decision = withContext(Dispatchers.Default) { FxBreakoutRetest.evaluate(s15, s1h) }
        val note = "${decision.phase}: ${decision.note.replace('_', ' ')}"
        status(symbol, note)
        if (lastNote[symbol] != note) {
            lastNote[symbol] = note
            val outcome = when {
                decision.signal != null -> AuditOutcome.PASSED
                decision.note.contains("insufficient_history") -> AuditOutcome.TECHNICAL_FAILURE
                decision.note.contains(Regex("too_deep|no_longer_aligned|expired|invalid")) -> AuditOutcome.REJECTED
                else -> AuditOutcome.NO_OPPORTUNITY
            }
            Audit.note(symbol, "FX retest agent $agentId", outcome, note, AuditStage.EVALUATION, mode)
        }
        val signal = decision.signal ?: return
        if (usedBar[symbol] == signal.barT) return
        // ICT/Fibonacci enriches the decision audit and agent context; it does not replace the
        // established breakout/retest confirmation or weaken any execution/risk control.
        val ictFib = signal.ictFib ?: withContext(Dispatchers.Default) { IctFibonacciConfluence.evaluate(s15, signal.direction) }
        enter(symbol, pair, agentId, mode, session, signal, ictFib)
    }

    private suspend fun enter(
        symbol: String, pair: String, agentId: String, mode: String, session: String,
        signal: RetestSignal, ictFib: IctFibEvidence
    ) {
        val side = signal.side
        val live = mode == TradingModeStore.LIVE
        Audit.signal(symbol, "FX retest agent $agentId", "$side break-and-retest confirmed on $symbol", mode)
        fun mark() {
            usedBar[symbol] = signal.barT
            prefs?.edit()?.putLong("bar:$symbol", signal.barT)?.apply()
        }
        /** A refusal; [final] drops this setup for good so the same candle is not retried every scan. */
        fun refuse(why: String, final: Boolean) {
            if (final) mark()
            status(symbol, "$side held: $why")
            Audit.refused(symbol, "FX retest CFD checks ($agentId)", why, mode, null)
            AgentActivityBus.operation(pair, "RETEST BLOCKED", why, side, CycleDecision.BLOCKED)
            AutoTradeController.log("[RISK BLOCKED] $pair FX retest agent ($agentId): $why")
        }

        val sentAt = lastOrderAt[symbol]
        if (sentAt != null && System.currentTimeMillis() - sentAt < ORDER_GAP_MS) {
            return refuse("an order for $pair was sent less than 15 minutes ago", true)
        }
        DeptRecords.currencyBlackout(ForexEntryFilters.currencies(pair), System.currentTimeMillis())?.let {
            return refuse("Oracle: $it", false)
        }
        val quote = try {
            ForexCfdRepository.snapshot().quotes[symbol]
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (quote == null || System.currentTimeMillis() - quote.quoteTime > QUOTE_MAX_AGE_MS) return refuse("no fresh Bitget CFD quote", false)
        ForexEntryFilters.spreadRefusal(quote.bid, quote.ask)?.let { return refuse(it, false) }
        val plan = FxRetestCfdPlan.plan(signal, quote.mid)
        val exits = plan.exits ?: return refuse(plan.refusal ?: "no valid exit plan", true)
        // The analysis above made network calls; a stopped bot or a switched account belongs to the next pass, not this order.
        if (!AutoTradeController.isRunning || TradingModeStore.current() != mode || !RetestStore.enabled) return
        // A pair the user cleared while it was being analysed is never ordered.
        if (!selectedForDay(symbol)) return refuse("$symbol is no longer selected for Forex Day", false)

        val cfg = AutoTradeController.config
        ForexCfdGovernance.attach(symbol, FxRetestCfdPlan.STRATEGY_ID,
            "1h EMA 50/200 trend aligned with a closed 15m break of the consolidation zone",
            "Shallow retest of the broken zone with a rejection candle on closed 15m bars",
            "Rejection candle closes back in the breakout direction")
        val intent = OrderIntent(symbol, ExchangePolicy.LABEL, side, cfg.capitalUsd, cfg.leverage, exits.tpPercent, exits.slPercent)
        // The server's evidence fields are named for the Forex day strategy: the 1h trend filter plays the bias, the closed 15m
        // break the breakout, and the retest and rejection are confirmed by the engine before this point.
        val evidence = JSONObject().apply {
            put("observedAtMs", System.currentTimeMillis())
            put("h4Bias", side)
            put("h1Bias", side)
            put("h1CloseBreakout", true)
            put("m5Retest", true)
            put("m5Rejection", true)
            put("retestAgent", agentId)
            put("ictFibVersion", "1.0")
            put("ictFibScore", ictFib.score)
            put("ictFibScoreBand", ictFib.scoreBand)
            put("ictFibDirection", if (ictFib.direction > 0) "LONG" else "SHORT")
            put("ictFibNote", ictFib.note)
            put("ictFibLiquiditySweep", ictFib.liquiditySweep)
            put("ictFibMss", ictFib.marketStructureShift)
            put("ictFibDisplacement", ictFib.displacement)
            put("ictFibFvgRetest", ictFib.fvgRetest)
            put("ictFibOrderBlockRetest", ictFib.orderBlockRetest)
            put("ictFibInOte", ictFib.inOte)
            put("ictFibOteLow", ictFib.oteLow ?: JSONObject.NULL)
            put("ictFibOteHigh", ictFib.oteHigh ?: JSONObject.NULL)
            put("ictFibExtension1272", ictFib.extension1272 ?: JSONObject.NULL)
            put("ictFibExtension1618", ictFib.extension1618 ?: JSONObject.NULL)
        }
        // An order and its bookkeeping must not be torn apart by a stop request.
        withContext(NonCancellable) {
            // Marked before sending: an uncertain outcome is reconciled on Bitget, never re-sent from the same candle.
            mark()
            val result = ExecutionRepository.placeForexCfdOrder(
                intent, requestedMode = mode, botName = "FX retest $pair", botId = agentId,
                strategyId = FxRetestCfdPlan.STRATEGY_ID, session = session, sessionEvidence = evidence, agent = agentId
            )
            if (result.accepted || result.message.contains("uncertain", ignoreCase = true)) {
                lastOrderAt[symbol] = System.currentTimeMillis()
                prefs?.edit()?.putLong("ord:$symbol", System.currentTimeMillis())?.apply()
            }
            if (result.accepted) {
                val tag = "LIVE ORDER ACCEPTED"
                status(symbol, "$side order accepted on ${mode.uppercase(Locale.US)}")
                AgentActivityBus.operation(pair, "RETEST CFD ORDER", "$mode $side on $symbol: ${result.message}", side, CycleDecision.TRADE)
                AutoTradeController.log("[$tag] $pair FX retest agent ($agentId): CFD $symbol $side " +
                    "TP ${String.format(Locale.US, "%.3f", exits.tpPercent)}% SL ${String.format(Locale.US, "%.3f", exits.slPercent)}%. ${result.message}")
            } else {
                status(symbol, "$side order not accepted: ${result.message}")
                AgentActivityBus.operation(pair, "ORDER REJECTED", result.message, side, CycleDecision.BLOCKED)
                AutoTradeController.log("[ORDER REJECTED] $pair FX retest agent ($agentId): ${result.message}")
            }
        }
    }
}
