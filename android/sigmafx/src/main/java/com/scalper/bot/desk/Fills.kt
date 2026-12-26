package com.scalper.bot.desk

import com.scalper.bot.strategy.Series

data class BookLevel(val price: Double, val qty: Double)

/**
 * What a forward trade should cost, taken from the live order book and funding rate: half the spread plus the price impact of
 * walking the book for the trade's size, and funding for as long as the trade is held.
 */
data class FillQuote(
    val halfSpreadPct: Double,
    val impactPct: Double,
    /** Funding in percent per 8 hours; positive means longs pay shorts. */
    val fundingPctPer8h: Double,
    val source: String
) {
    val slipPct: Double get() = halfSpreadPct + impactPct
}

object FillModel {
    /** Bitget's standard funding baseline, used (and labelled as assumed) when no live rate is available. */
    const val ASSUMED_FUNDING_PCT_PER_8H = 0.01
    private const val MAX_IMPACT_PCT = 1.0

    /**
     * [bids] best first, [asks] best first. [notionalUsd] is the size being simulated. [fundingRate] is the exchange's fractional
     * rate per funding interval (0.0001 = 0.01%), or null when unknown.
     */
    fun fromBook(bids: List<BookLevel>, asks: List<BookLevel>, notionalUsd: Double, fundingRate: Double?): FillQuote? {
        val bid = bids.firstOrNull()?.price ?: return null
        val ask = asks.firstOrNull()?.price ?: return null
        if (!bid.isFinite() || !ask.isFinite() || bid <= 0.0 || ask < bid) return null
        val mid = (bid + ask) / 2.0
        val half = (ask - bid) / mid / 2.0 * 100.0
        val impact = (sideImpact(asks, notionalUsd, mid, true) + sideImpact(bids, notionalUsd, mid, false)) / 2.0
        val funding = fundingRate?.takeIf { it.isFinite() }?.let { it * 100.0 }
        return FillQuote(half, impact, funding ?: ASSUMED_FUNDING_PCT_PER_8H,
            if (funding != null) "live book and funding" else "live book, assumed funding")
    }

    /** Extra price paid beyond the best level when filling [notionalUsd] through [levels]. Thin books cap at [MAX_IMPACT_PCT]. */
    private fun sideImpact(levels: List<BookLevel>, notionalUsd: Double, mid: Double, buying: Boolean): Double {
        if (notionalUsd <= 0.0) return 0.0
        var remaining = notionalUsd
        var cost = 0.0
        var qty = 0.0
        for (l in levels) {
            if (l.price <= 0.0 || l.qty <= 0.0) continue
            val take = minOf(remaining, l.price * l.qty)
            cost += take
            qty += take / l.price
            remaining -= take
            if (remaining <= 1e-9) break
        }
        if (remaining > 1e-9 || qty <= 0.0) return MAX_IMPACT_PCT
        val avg = cost / qty
        val best = levels.first().price
        val worse = if (buying) avg - best else best - avg
        return (worse / mid * 100.0).coerceIn(0.0, MAX_IMPACT_PCT)
    }
}

/** Refuses to feed the desk candles it cannot trust: stale, gapped, malformed or empty-volume data creates false outcomes. */
data class DataQualityReport(val ok: Boolean, val issues: List<String>)

object DataQuality {
    /** [intervalMs] is the candle length. The last candle may still be forming. */
    fun check(s: Series, intervalMs: Long, nowMs: Long, lookback: Int = 48): DataQualityReport {
        val issues = ArrayList<String>()
        val n = s.size
        if (n < 60) return DataQualityReport(false, listOf("Only $n candles"))
        val from = maxOf(1, n - lookback)
        var malformed = 0
        var gaps = 0
        var disorder = 0
        for (i in n - lookback.coerceAtMost(n) until n) {
            val o = s.o[i]; val h = s.h[i]; val l = s.l[i]; val c = s.c[i]; val v = s.v[i]
            val finite = o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite() && v.isFinite()
            if (!finite || o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0 || v < 0.0 || h < l ||
                o > h * (1 + 1e-9) || o < l * (1 - 1e-9) || c > h * (1 + 1e-9) || c < l * (1 - 1e-9)) malformed++
        }
        for (i in from until n) {
            val d = s.t[i] - s.t[i - 1]
            if (d <= 0L) disorder++ else if (d > intervalMs * 3 / 2) gaps++
        }
        if (malformed > 0) issues += "$malformed malformed candle(s)"
        if (disorder > 0) issues += "$disorder duplicate or out-of-order candle(s)"
        if (gaps > 0) issues += "$gaps missing candle gap(s) in the last $lookback"
        val age = nowMs - s.t[n - 1]
        if (age > intervalMs * 5 / 2) issues += "Latest candle is ${age / 60_000L} min old"
        var flat = true
        for (i in maxOf(0, n - 20) until n - 1) if (s.v[i] > 0.0) { flat = false; break }
        if (flat) issues += "No traded volume in the last 20 candles"
        return DataQualityReport(issues.isEmpty(), issues)
    }
}

/**
 * Rolling re-validation. An agent's frozen parameters are re-tested on the most recent data in consecutive folds, so decay shows
 * up as soon as the market stops rewarding the rules instead of after a long losing streak.
 */
data class WalkForwardResult(val testable: Int, val failed: Int, val decayed: Boolean, val summary: String)

object WalkForward {
    fun check(
        agent: DeskAgent, params: StyleParams, s: Series, folds: Int = 3, share: Double = 0.45, costs: CostModel = CostModel()
    ): WalkForwardResult {
        val n = s.size
        if (n < 300) return WalkForwardResult(0, 0, false, "Not enough data to re-validate")
        val start = (n * (1.0 - share)).toInt()
        val len = (n - start) / folds
        val signal = AgentSignals.build(agent, s, params)
        var testable = 0
        var failed = 0
        for (k in 0 until folds) {
            val from = start + k * len
            val to = if (k == folds - 1) n else from + len
            val r = DeskBacktester.run(s, signal, params, from = from, to = to, costs = costs)
            if (r.trades >= 4) {
                testable++
                if (r.profitFactor < 1.0 && r.netPct < 0.0) failed++
            }
        }
        val decayed = testable >= 2 && failed * 2 > testable
        val summary = if (testable == 0) "Too few trades in fresh data to re-validate" else "$failed of $testable fresh folds lost money"
        return WalkForwardResult(testable, failed, decayed, summary)
    }
}

/** A faster-than-real-time rerun of the desk over saved candles. */
data class ReplayAgent(val agentId: String, val trades: Int, val netPct: Double, val winRatePct: Double)

data class ReplaySummary(val symbol: String, val steps: Int, val opened: Int, val closed: Int, val netPct: Double, val agents: List<ReplayAgent>, val note: String)

object DeskReplay {
    const val NOTE = "In-sample illustration: agent parameters were tuned on part of this history, so this shows behaviour, not verified performance."

    /** Runs [desk] and a fresh book over [s] from candle [from] onward. Pass a copy of the live desk; it is changed. */
    fun run(desk: TradingDesk, symbol: String, s: Series, from: Int = 300, quote: FillQuote? = null): ReplaySummary {
        val book = ShadowBook()
        var opened = 0
        var closed = 0
        var steps = 0
        val start = maxOf(from, 100)
        for (n in start until s.size) {
            val r = DeskCycle.step(desk, book, symbol, s.slice(0, n + 1), s.t[n], fill = quote) ?: continue
            steps++
            opened += r.opened.size
            closed += r.closed.size
        }
        val outcomes = desk.outcomes().filter { it.atMs >= s.t[start] }
        val agents = desk.agents().map { a ->
            val mine = outcomes.filter { it.agentId == a.id }
            ReplayAgent(a.id, mine.size, mine.sumOf { it.pct }, if (mine.isEmpty()) 0.0 else mine.count { it.pct > 0 } * 100.0 / mine.size)
        }.filter { it.trades > 0 }.sortedByDescending { it.netPct }
        return ReplaySummary(symbol, steps, opened, closed, agents.sumOf { it.netPct }, agents, NOTE)
    }
}

/** Decides whether a cloud copy of the desk should replace the local one. Never merges: the copy with more evidence wins. */
object DeskSync {
    fun score(text: String?): Int {
        if (text.isNullOrBlank()) return 0
        var verified = 0
        var promoted = 0
        text.lineSequence().forEach { line ->
            val f = line.split('\t')
            when {
                f.size >= 7 && f[0] == "O" && (f[6] == "SHADOW" || f[6] == "LIVE") -> verified++
                f.size >= 5 && f[0] == "A" && f[3] != "-" -> promoted++
            }
        }
        return verified + 10 * promoted
    }

    /** True when the cloud copy holds strictly more verified evidence than the local one. */
    fun adoptCloud(local: String?, cloud: String?): Boolean = score(cloud) > score(local)

}
