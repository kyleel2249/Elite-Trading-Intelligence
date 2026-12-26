package com.scalper.bot.desk.intel

import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Real taker (aggressor) volume per candle, built from exchange trade prints. [covered] marks candles the feed saw in full
 * (null = all of them); [absorption] / [absorptionScore] carry absorption measured from prints and the book at a resting
 * level (null = not measured). Candles without real coverage fall back to candle-derived proxies, flagged per bar.
 */
class BarFlow(
    val buyVolume: DoubleArray,
    val sellVolume: DoubleArray,
    val covered: BooleanArray? = null,
    val absorption: IntArray? = null,
    val absorptionScore: DoubleArray? = null
)

/** What an order-flow value on one bar rests on. */
object FlowBasis {
    /** Estimated from the candle's shape (close location, wicks). Not order flow. */
    const val PROXY = 0
    /** Real aggressor volume from trade prints. */
    const val PRINTS = 1
    /** Real prints plus the resting book at the level (measured absorption). */
    const val MEASURED = 2
}

/**
 * Order flow, one value per bar, causal. [proxy] is true unless every bar has real prints; per-bar bases say exactly what
 * each value rests on ([FlowBasis]).
 * delta/aggression: real aggressor volume where the bar is covered, else the candle proxy.
 * cvd: proxy CVD over the whole series (legacy, comparable everywhere). realCvd: CVD from real prints, NaN where uncovered,
 * restarting after any gap in coverage.
 * divergence: +1 price at a new low while CVD holds above its low, -1 mirror at highs. Uses realCvd when the whole lookback
 * window is covered (divergenceBasis = PRINTS), else the proxy CVD.
 * absorption: +1 bids absorbed selling (bullish), -1 offers absorbed buying. MEASURED when the book meter saw it at a level,
 * PRINTS when real aggressor volume ran against the candle's close location, otherwise the wick-based PROXY.
 * imbalanceRun: signed count of consecutive bars with |aggression| >= 0.5.
 */
class OrderFlow(
    val proxy: Boolean,
    val delta: DoubleArray,
    val aggression: DoubleArray,
    val cvd: DoubleArray,
    val deltaZ: DoubleArray,
    val volZ: DoubleArray,
    val divergence: IntArray,
    val absorption: IntArray,
    val absorptionScore: DoubleArray,
    val imbalanceRun: IntArray,
    val realBar: BooleanArray = BooleanArray(delta.size),
    val realCvd: DoubleArray = DoubleArray(delta.size) { Double.NaN },
    val divergenceBasis: IntArray = IntArray(delta.size),
    val absorptionBasis: IntArray = IntArray(delta.size)
)

object OrderFlowEngine {
    const val WINDOW = 20

    fun compute(s: Series, atr: DoubleArray, flow: BarFlow? = null): OrderFlow {
        val n = s.size
        val usable = flow != null && flow.buyVolume.size == n && flow.sellVolume.size == n &&
            (flow.covered == null || flow.covered.size == n)
        val realBar = BooleanArray(n) { usable && (flow!!.covered?.get(it) ?: true) }
        val proxyDelta = DoubleArray(n) { i ->
            val range = s.h[i] - s.l[i]
            if (range > 0.0) s.v[i] * ((s.c[i] - s.l[i]) - (s.h[i] - s.c[i])) / range else 0.0
        }
        val delta = DoubleArray(n) { i -> if (realBar[i]) flow!!.buyVolume[i] - flow.sellVolume[i] else proxyDelta[i] }
        val aggr = DoubleArray(n) { i ->
            val vol = if (realBar[i]) flow!!.buyVolume[i] + flow.sellVolume[i] else s.v[i]
            if (vol > 0.0) (delta[i] / vol).coerceIn(-1.0, 1.0) else 0.0
        }
        return finish(s, atr, realBar, delta, proxyDelta, aggr, if (usable) flow else null)
    }

    private fun finish(
        s: Series, atr: DoubleArray, realBar: BooleanArray, delta: DoubleArray, proxyDelta: DoubleArray,
        aggr: DoubleArray, flow: BarFlow?
    ): OrderFlow {
        val n = s.size
        val allReal = n > 0 && realBar.all { it }
        // Proxy CVD stays the comparable series everywhere; when every bar is real it equals the real CVD.
        val cvd = DoubleArray(n)
        var acc = 0.0
        for (i in 0 until n) { acc += if (allReal) delta[i] else proxyDelta[i]; cvd[i] = acc }
        val realCvd = DoubleArray(n) { Double.NaN }
        var racc = 0.0
        for (i in 0 until n) {
            if (!realBar[i]) { racc = 0.0; continue }
            racc += delta[i]; realCvd[i] = racc
        }
        val divBasis = IntArray(n)
        val absBasis = IntArray(n)
        val volZ = DoubleArray(n)
        val deltaZ = DoubleArray(n)
        val div = IntArray(n)
        val absorb = IntArray(n)
        val score = DoubleArray(n)
        val run = IntArray(n)
        for (i in 0 until n) {
            if (i >= 1) {
                run[i] = when {
                    aggr[i] >= 0.5 -> if (run[i - 1] > 0) run[i - 1] + 1 else 1
                    aggr[i] <= -0.5 -> if (run[i - 1] < 0) run[i - 1] - 1 else -1
                    else -> 0
                }
            } else run[i] = if (aggr[i] >= 0.5) 1 else if (aggr[i] <= -0.5) -1 else 0
            if (i < WINDOW) continue
            // Divergence on real CVD only when the bar and its whole lookback are covered by one unbroken feed run.
            var windowReal = realBar[i]
            for (j in i - WINDOW until i) if (!realBar[j]) { windowReal = false; break }
            val cv = if (windowReal) realCvd else cvd
            val dl = if (windowReal) delta else proxyDelta
            var mv = 0.0
            var md = 0.0
            var mad = 0.0
            var lowest = Double.POSITIVE_INFINITY
            var highest = Double.NEGATIVE_INFINITY
            var cMin = Double.POSITIVE_INFINITY
            var cMax = Double.NEGATIVE_INFINITY
            for (j in i - WINDOW until i) {
                mv += s.v[j]; md += dl[j]; mad += abs(dl[j])
                lowest = min(lowest, s.l[j]); highest = max(highest, s.h[j])
                cMin = min(cMin, cv[j]); cMax = max(cMax, cv[j])
            }
            mv /= WINDOW; md /= WINDOW; mad /= WINDOW
            var vv = 0.0
            var dv = 0.0
            for (j in i - WINDOW until i) { vv += (s.v[j] - mv) * (s.v[j] - mv); dv += (dl[j] - md) * (dl[j] - md) }
            val vs = sqrt(vv / WINDOW)
            val ds = sqrt(dv / WINDOW)
            volZ[i] = if (vs > 0.0) (s.v[i] - mv) / vs else 0.0
            deltaZ[i] = if (ds > 0.0) (dl[i] - md) / ds else 0.0
            val eps = 0.5 * mad
            if (s.l[i] <= lowest && cv[i] > cMin + eps) div[i] = 1
            else if (s.h[i] >= highest && cv[i] < cMax - eps) div[i] = -1
            if (div[i] != 0) divBasis[i] = if (windowReal) FlowBasis.PRINTS else FlowBasis.PROXY

            // Absorption measured at a resting level (prints + book) outranks every inference from the candle.
            val measured = if (realBar[i]) flow?.absorption?.getOrNull(i) ?: 0 else 0
            if (measured != 0) {
                absorb[i] = measured
                score[i] = max(volZ[i], 1.0) * (flow?.absorptionScore?.getOrNull(i) ?: 1.0)
                absBasis[i] = FlowBasis.MEASURED
                continue
            }

            val range = s.h[i] - s.l[i]
            val prevAtr = max(atr[i - 1], 1e-12)
            if (range > 0.0 && volZ[i] >= 1.0 && range <= 1.2 * prevAtr) {
                val loc = (s.c[i] - s.l[i]) / range
                val lowerWick = (min(s.o[i], s.c[i]) - s.l[i]) / range
                val upperWick = (s.h[i] - max(s.o[i], s.c[i])) / range
                if (realBar[i]) {
                    if (aggr[i] <= -0.15 && loc >= 0.5) { absorb[i] = 1; score[i] = volZ[i] * (0.5 + abs(aggr[i])) }
                    else if (aggr[i] >= 0.15 && loc <= 0.5) { absorb[i] = -1; score[i] = volZ[i] * (0.5 + abs(aggr[i])) }
                    if (absorb[i] != 0) absBasis[i] = FlowBasis.PRINTS
                } else {
                    if (lowerWick >= 0.4 && loc >= 0.5) { absorb[i] = 1; score[i] = volZ[i] * lowerWick }
                    else if (upperWick >= 0.4 && loc <= 0.5) { absorb[i] = -1; score[i] = volZ[i] * upperWick }
                    if (absorb[i] != 0) absBasis[i] = FlowBasis.PROXY
                }
            }
        }
        return OrderFlow(!allReal, delta, aggr, cvd, deltaZ, volZ, div, absorb, score, run, realBar, realCvd, divBasis, absBasis)
    }
}
