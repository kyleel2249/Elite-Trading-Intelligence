package com.scalper.bot.trading

import com.scalper.bot.desk.Ind
import com.scalper.bot.desk.MarketRegime as DeskRegime
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.desk.intel.LiquidityEngine
import com.scalper.bot.desk.intel.StructureEngine
import com.scalper.bot.strategy.Series
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs

/**
 * Independent, evidence-based agent voting. Pure Kotlin and deterministic.
 *
 * Each directional agent reads market data only. Its input type holds no proposed side, no strategy, no signal tags and no
 * other agent's vote, so it cannot echo the bot that wants to trade. A vote must cite what was observed, otherwise it is an
 * abstention. Two votes resting on the same candle count once. The two gate agents (execution, risk) never add direction.
 */
data class AgentBallot(
    val family: EvidenceFamily,
    val agent: String,
    /** Directional agents: +1 long, -1 short, 0 abstain. Gate agents: always 0. */
    val direction: Int,
    val evidence: String,
    /** The observation the vote rests on. Votes sharing one are not independent. */
    val observation: String = "",
    /** Gate agents only: whether the gate passed. */
    val gate: Boolean? = null
)

/** Everything a directional agent may see. */
class MarketEvidence(val series: Series, val flow: OrderFlowSnapshot? = null) {
    val last = series.size - 1
    val atr = Ind.atr(series, 14)
    val structure = StructureEngine.compute(series, atr, 2)
}

/** What the execution gate may see. [serverQuoted] marks markets whose quote and spread the server checks (Forex CFD). */
data class QuoteEvidence(val price: Double?, val bid: Double? = null, val ask: Double? = null, val serverQuoted: Boolean = false)

object VotingAgents {
    const val STRUCTURE_LOOKBACK = 40
    const val SWEEP_LOOKBACK = 12
    const val MOMENTUM_WINDOW = 8
    const val MOMENTUM_ATR = 1.5
    const val MOMENTUM_ATR_NO_VOLUME = 2.5
    const val MOMENTUM_VOLUME_RATIO = 1.2
    const val MIN_PRINTS = 20
    const val OPPOSING_BOOK = 0.2
    const val MAX_SPREAD_BPS = 15.0
    const val MAX_DRIFT_ATR = 1.5
    const val MIN_STOP_ATR = 0.5

    private fun f(v: Double, dp: Int = 2) = String.format(Locale.US, "%.${dp}f", v)
    private fun price(v: Double) = if (v >= 100) f(v) else f(v, 5)
    private fun word(d: Int) = if (d > 0) "bullish" else "bearish"

    private fun abstain(family: EvidenceFamily, agent: String, why: String) = AgentBallot(family, agent, 0, why)

    fun structure(m: MarketEvidence): AgentBallot {
        val family = EvidenceFamily.MARKET_STRUCTURE
        val agent = "Structure agent"
        val s = m.series
        val i = (m.last downTo maxOf(0, m.last - STRUCTURE_LOOKBACK)).firstOrNull { m.structure.event[it] != 0 }
            ?: return abstain(family, agent, "no break of structure in the last $STRUCTURE_LOOKBACK candles")
        val dir = if (m.structure.event[i] > 0) 1 else -1
        val ema = Ind.ema(s.c, 50)[m.last]
        if ((s.c[m.last] - ema) * dir <= 0.0) return abstain(family, agent, "the ${word(dir)} break was not held: close is on the wrong side of EMA50")
        val kind = if (abs(m.structure.event[i]) == 2) "change of character" else "break of structure"
        return AgentBallot(family, agent, dir,
            "${word(dir)} $kind ${m.last - i} candle(s) ago at ${price(s.c[i])}; close ${price(s.c[m.last])} vs EMA50 ${price(ema)}", "bar:${s.t[i]}")
    }

    fun liquidity(m: MarketEvidence): AgentBallot {
        val family = EvidenceFamily.LIQUIDITY
        val agent = "Liquidity agent"
        val s = m.series
        val liq = LiquidityEngine.compute(s, m.atr, m.structure.trend, 2)
        val i = (m.last downTo maxOf(0, m.last - SWEEP_LOOKBACK + 1)).firstOrNull { liq.sweep[it] != 0 }
            ?: return abstain(family, agent, "no liquidity sweep in the last $SWEEP_LOOKBACK candles")
        val dir = liq.sweep[i]
        val extreme = if (dir > 0) s.l[i] else s.h[i]
        if ((i + 1..m.last).any { (s.c[it] - extreme) * dir < 0.0 }) return abstain(family, agent, "the sweep failed: price later closed beyond its wick")
        val side = if (dir > 0) "sell-side" else "buy-side"
        return AgentBallot(family, agent, dir,
            "$side liquidity at ${price(liq.sweepLevel[i])} swept and rejected ${m.last - i} candle(s) ago (${f(liq.sweepDepthAtr[i])} ATR beyond)", "bar:${s.t[i]}")
    }

    fun momentum(m: MarketEvidence): AgentBallot {
        val family = EvidenceFamily.MOMENTUM_VOLUME
        val agent = "Momentum agent"
        val s = m.series
        val from = m.last - MOMENTUM_WINDOW
        val atr = m.atr[from]
        if (from < 20 || atr <= 0.0) return abstain(family, agent, "not enough history")
        val move = (s.c[m.last] - s.c[from]) / atr
        val dir = if (move > 0) 1 else -1
        val impulse = (from + 1..m.last).maxByOrNull { (s.c[it] - s.o[it]) * dir }!!
        val prior = (from - 19..from).sumOf { s.v[it] } / 20.0
        val hasVolume = prior > 0.0
        val need = if (hasVolume) MOMENTUM_ATR else MOMENTUM_ATR_NO_VOLUME
        if (abs(move) < need) return abstain(family, agent, "net move over $MOMENTUM_WINDOW candles is ${f(move)} ATR, under $need ATR")
        val ratio = if (hasVolume) s.v[impulse] / prior else 0.0
        if (hasVolume && ratio < MOMENTUM_VOLUME_RATIO) return abstain(family, agent, "move of ${f(move)} ATR without volume: impulse candle is ${f(ratio)}x average")
        val rsi = Ind.rsi(s.c, 14)[m.last]
        if ((rsi - 50.0) * dir <= 0.0) return abstain(family, agent, "RSI ${f(rsi, 0)} does not agree with the move")
        val volume = if (hasVolume) "impulse volume ${f(ratio)}x average" else "no volume reported, so a larger move was required"
        return AgentBallot(family, agent, dir, "${f(move)} ATR over $MOMENTUM_WINDOW candles, RSI ${f(rsi, 0)}, $volume", "bar:${s.t[impulse]}")
    }

    /** Real trade prints only. Candle shapes are never treated as order flow. */
    fun orderFlow(m: MarketEvidence): AgentBallot {
        val family = EvidenceFamily.ORDER_FLOW
        val agent = "Order-flow agent"
        val tape = m.flow?.tape ?: return abstain(family, agent, "no trade prints for this market")
        if (tape.prints < MIN_PRINTS) return abstain(family, agent, "only ${tape.prints} prints, under $MIN_PRINTS")
        val dir = listOf(1, -1).firstOrNull { tape.cvdConfirms(it) && tape.aggressionConfirms(it) }
            ?: return abstain(family, agent, "no one-sided aggression: buy share ${f(tape.buyShare * 100, 0)}%")
        val ofi = m.flow.depth?.ofiNormalized
        if (ofi != null && ofi * dir < -OPPOSING_BOOK) return abstain(family, agent, "tape and order book disagree (OFI ${f(ofi)})")
        return AgentBallot(family, agent, dir,
            "buy share ${f(tape.buyShare * 100, 0)}% over ${tape.prints} prints, CVD slope ${f(tape.cvdSlope)}" +
                (ofi?.let { ", OFI ${f(it)}" } ?: ""), "tape:${m.series.t[m.last]}")
    }

    fun execution(m: MarketEvidence, q: QuoteEvidence): AgentBallot {
        val family = EvidenceFamily.EXECUTION
        val agent = "Execution agent"
        fun gate(ok: Boolean, why: String) = AgentBallot(family, agent, 0, why, gate = ok)
        val price = q.price
        if (price == null || !price.isFinite() || price <= 0.0) {
            return if (q.serverQuoted) gate(true, "quote age and spread are checked by the server for this market")
            else gate(false, "no live price")
        }
        val atr = m.atr[m.last]
        val drift = if (atr > 0.0) abs(price - m.series.c[m.last]) / atr else 0.0
        if (drift > MAX_DRIFT_ATR) return gate(false, "price has run ${f(drift)} ATR from the last closed candle")
        val bid = q.bid
        val ask = q.ask
        val spread = if (bid != null && ask != null && bid > 0.0 && ask >= bid) (ask - bid) / ((ask + bid) / 2.0) * 10_000.0 else null
        if (spread != null && spread > MAX_SPREAD_BPS) return gate(false, "spread ${f(spread, 1)} bps is over ${f(MAX_SPREAD_BPS, 0)} bps")
        return gate(true, "price ${f(drift)} ATR from last close" + (spread?.let { ", spread ${f(it, 1)} bps" } ?: ", spread not measured"))
    }

    fun risk(m: MarketEvidence, stopPercent: Double): AgentBallot {
        val family = EvidenceFamily.RISK_REGIME
        val agent = "Risk agent"
        fun gate(ok: Boolean, why: String) = AgentBallot(family, agent, 0, why, gate = ok)
        val s = m.series
        // A feed without volume must not read as a dead market.
        val judged = if (s.v.any { it > 0.0 }) s else Series(s.t, s.o, s.h, s.l, s.c, DoubleArray(s.size) { 1.0 })
        val regime = RegimeDetector.detect(judged)
        if (regime.regime == DeskRegime.UNKNOWN || regime.regime == DeskRegime.VOLATILE || regime.regime == DeskRegime.LOW_LIQUIDITY) {
            return gate(false, "${regime.regime}: ${regime.reason}")
        }
        val atrPct = m.atr[m.last] / s.c[m.last] * 100.0
        if (!stopPercent.isFinite() || stopPercent <= 0.0) return gate(false, "no stop distance")
        if (stopPercent < MIN_STOP_ATR * atrPct) return gate(false, "stop ${f(stopPercent, 3)}% is inside normal noise (ATR ${f(atrPct, 3)}%)")
        return gate(true, "${regime.regime}; stop ${f(stopPercent, 3)}% vs ATR ${f(atrPct, 3)}%")
    }

    /** All six ballots. No agent receives the proposed side. */
    fun poll(market: MarketEvidence, quote: QuoteEvidence, stopPercent: Double): List<AgentBallot> = listOf(
        structure(market), liquidity(market), momentum(market), orderFlow(market),
        execution(market, quote), risk(market, stopPercent)
    )
}

enum class VoteOutcome { APPROVED, REJECTED, NO_DATA }

data class VoteTally(
    val outcome: VoteOutcome,
    /** Independent observations for and against the proposed side. */
    val support: Int,
    val oppose: Int,
    val ballots: List<AgentBallot>,
    val reason: String
) {
    val passed: Boolean get() = outcome == VoteOutcome.APPROVED
}

object VoteCount {
    /** Counts the ballots against the side an agent wants to trade (+1 long, -1 short). */
    fun tally(side: Int, ballots: List<AgentBallot>): VoteTally {
        val directional = ballots.filter { it.family.directional && it.direction != 0 && it.evidence.isNotBlank() }
        // One observation is one vote; an observation read both ways proves neither.
        val observations = directional.groupBy { it.observation.ifBlank { it.agent } }
            .values.mapNotNull { votes -> votes.map { it.direction }.distinct().singleOrNull() }
        val support = observations.count { it == side }
        val oppose = observations.count { it == -side }
        val need = ApprovalStandard.MIN_DIRECTIONAL_FAMILIES
        val gates = listOf(EvidenceFamily.EXECUTION, EvidenceFamily.RISK_REGIME)
        val failed = gates.mapNotNull { family ->
            val b = ballots.firstOrNull { it.family == family }
            if (b?.gate == true) null else "${b?.agent ?: family.key}: ${b?.evidence ?: "no ballot"}"
        }
        val problems = ArrayList<String>()
        if (side == 0) problems += "no side proposed"
        if (support < need) problems += "$support of $need independent observations support it"
        if (oppose > 0 && oppose >= support) problems += "$oppose oppose against $support in favour"
        problems += failed
        val reason = if (problems.isEmpty()) "$support independent observation(s) support, $oppose oppose; execution and risk passed"
        else problems.joinToString("; ")
        return VoteTally(if (problems.isEmpty()) VoteOutcome.APPROVED else VoteOutcome.REJECTED, support, oppose, ballots, reason)
    }

    fun noData(reason: String) = VoteTally(VoteOutcome.NO_DATA, 0, 0, emptyList(), reason)
}

/** Where a failed independent vote stops an order. Only Live orders exist. */
enum class VoteEnforcement(val label: String) {
    ADVISORY("Record only"),
    LIVE_ONLY("Stop Live orders");

    fun blocks(live: Boolean): Boolean = live && this == LIVE_ONLY
}

/** One vote as recorded. [movePct] is filled in later from what price did, to score each agent. */
data class VoteRecord(
    val atMs: Long,
    val symbol: String,
    val interval: String,
    val barT: Long,
    val barClose: Double,
    val side: Int,
    val live: Boolean,
    val strategyId: String,
    val outcome: VoteOutcome,
    val stopped: Boolean,
    val reason: String,
    val ballots: List<AgentBallot>,
    val movePct: Double? = null
) {
    /** SHA-256 of what was decided, so an edited record is detectable. The later score is not part of it. */
    val fingerprint: String by lazy {
        val text = listOf(atMs, symbol, interval, barT, barClose, side, live, strategyId, outcome, stopped, reason,
            ballots.joinToString("|") { "${it.family}:${it.direction}:${it.gate}:${it.observation}:${it.evidence}" }).joinToString("~")
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

object VoteScorecard {
    const val HORIZON_BARS = 12

    /** Scores unresolved records of [symbol]/[interval] once [HORIZON_BARS] closed candles exist after them. */
    fun resolve(records: List<VoteRecord>, symbol: String, interval: String, s: Series): List<VoteRecord> = records.map { r ->
        if (r.movePct != null || r.symbol != symbol || r.interval != interval || r.barClose <= 0.0 || s.size == 0) return@map r
        val start = s.t.indexOfFirst { it == r.barT }
        if (start < 0 || start + HORIZON_BARS >= s.size) return@map r
        r.copy(movePct = (s.c[start + HORIZON_BARS] - r.barClose) / r.barClose * 100.0)
    }

    /** Agent name to (right calls, scored calls). Abstentions are not scored. */
    fun accuracy(records: List<VoteRecord>): Map<String, Pair<Int, Int>> {
        val out = sortedMapOf<String, Pair<Int, Int>>()
        for (r in records) {
            val move = r.movePct ?: continue
            if (move == 0.0) continue
            for (b in r.ballots) {
                if (!b.family.directional || b.direction == 0) continue
                val (right, total) = out[b.agent] ?: (0 to 0)
                out[b.agent] = (right + if (move * b.direction > 0) 1 else 0) to (total + 1)
            }
        }
        return out
    }
}

object VoteCodec {
    fun encode(records: List<VoteRecord>): String = JSONArray().also { out ->
        records.forEach { r ->
            val ballots = JSONArray()
            r.ballots.forEach {
                ballots.put(JSONObject().put("f", it.family.name).put("a", it.agent).put("d", it.direction).put("e", it.evidence)
                    .put("o", it.observation).apply { it.gate?.let { g -> put("g", g) } })
            }
            out.put(JSONObject().put("at", r.atMs).put("s", r.symbol).put("i", r.interval).put("t", r.barT).put("c", r.barClose)
                .put("side", r.side).put("live", r.live).put("id", r.strategyId).put("out", r.outcome.name).put("stop", r.stopped)
                .put("why", r.reason).put("b", ballots).apply { r.movePct?.let { put("move", it) } })
        }
    }.toString()

    /** Damaged entries are skipped, never guessed. */
    fun decode(text: String?): List<VoteRecord> {
        val array = runCatching { JSONArray(text!!) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            runCatching {
                val o = array.getJSONObject(i)
                val b = o.getJSONArray("b")
                VoteRecord(
                    o.getLong("at"), o.getString("s"), o.getString("i"), o.getLong("t"), o.getDouble("c"), o.getInt("side"),
                    o.getBoolean("live"), o.getString("id"), VoteOutcome.valueOf(o.getString("out")), o.getBoolean("stop"), o.getString("why"),
                    (0 until b.length()).map { k ->
                        val v = b.getJSONObject(k)
                        AgentBallot(EvidenceFamily.valueOf(v.getString("f")), v.getString("a"), v.getInt("d"), v.getString("e"), v.getString("o"),
                            if (v.has("g")) v.getBoolean("g") else null)
                    },
                    if (o.has("move")) o.getDouble("move") else null
                )
            }.getOrNull()
        }
    }
}
