package com.scalper.bot.desk

import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Department(val label: String) {
    DAY_TRADING("Day Trading"),
    SCALPING("Scalping")
}

/** Parameters one agent trades with. The lab searches this space independently for every agent. */
data class StyleParams(
    val fast: Int,
    val slow: Int,
    val thr: Double,
    val slPct: Double,
    val tpPct: Double,
    val maxBars: Int
) {
    fun encode(): String = listOf(fast, slow, thr, slPct, tpPct, maxBars).joinToString(",")

    companion object {
        fun decode(text: String): StyleParams? = try {
            val f = text.split(',')
            StyleParams(f[0].toInt(), f[1].toInt(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble(), f[5].toInt())
        } catch (_: RuntimeException) {
            null
        }
    }
}

class ParamRange(
    val fast: IntRange,
    val slow: IntRange,
    val thr: ClosedFloatingPointRange<Double>,
    val sl: ClosedFloatingPointRange<Double>,
    val tp: ClosedFloatingPointRange<Double>,
    val maxBars: IntRange
) {
    fun sample(r: java.util.Random): StyleParams {
        fun pickInt(x: IntRange): Int = x.first + r.nextInt(x.last - x.first + 1)
        fun pickDouble(x: ClosedFloatingPointRange<Double>): Double = x.start + r.nextDouble() * (x.endInclusive - x.start)
        fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
        val f = pickInt(fast)
        var sw = pickInt(slow)
        if (sw <= f) sw = f + 1
        return StyleParams(f, sw, round2(pickDouble(thr)), round2(pickDouble(sl)), round2(pickDouble(tp)), pickInt(maxBars))
    }
}

private fun dayRange(fast: IntRange, slow: IntRange, thr: ClosedFloatingPointRange<Double>) =
    ParamRange(fast, slow, thr, 0.4..1.5, 0.8..3.0, 40..120)

private fun scalpRange(fast: IntRange, slow: IntRange, thr: ClosedFloatingPointRange<Double>) =
    ParamRange(fast, slow, thr, 0.1..0.5, 0.15..0.8, 8..30)

/**
 * The agents: ten classic and ten institutional. [suited] lists the regimes each style is built for; the desk mutes a style outside them.
 * Order-flow and microstructure agents work from candle-derived proxies (no tape or order-book history exists for backtests),
 * and are named as proxies in their descriptions so nothing is claimed that the data cannot support.
 */
enum class AgentStyle(
    val department: Department,
    val label: String,
    val description: String,
    val suited: Set<MarketRegime>,
    val range: ParamRange
) {
    TREND_FOLLOWING(
        Department.DAY_TRADING, "Trend following", "Moving-average cross in the direction of the new trend",
        setOf(MarketRegime.TRENDING), dayRange(8..24, 30..90, 0.0..0.0)
    ),
    SMC(
        Department.DAY_TRADING, "SMC trading", "Liquidity sweep of a swing high/low that closes back inside (smart-money reversal)",
        setOf(MarketRegime.RANGING, MarketRegime.VOLATILE), dayRange(5..12, 20..60, 0.1..0.8)
    ),
    BREAKOUT(
        Department.DAY_TRADING, "Breakout trading", "Close beyond the prior range high/low on range expansion",
        setOf(MarketRegime.TRENDING, MarketRegime.VOLATILE), dayRange(5..12, 20..60, 1.0..2.5)
    ),
    SESSION(
        Department.DAY_TRADING, "Session trading", "First break of the UTC-day opening range",
        setOf(MarketRegime.TRENDING, MarketRegime.VOLATILE), dayRange(3..12, 13..40, 0.0..0.0)
    ),
    PULLBACK(
        Department.DAY_TRADING, "Pullback trading", "RSI dip inside an established trend, entered as it turns",
        setOf(MarketRegime.TRENDING), dayRange(5..14, 30..90, 30.0..45.0)
    ),
    MOMENTUM_SCALP(
        Department.SCALPING, "Momentum scalping", "Short burst of directional movement on above-average volume",
        setOf(MarketRegime.TRENDING, MarketRegime.VOLATILE), scalpRange(3..8, 15..40, 1.0..2.5)
    ),
    LIQUIDITY_SCALP(
        Department.SCALPING, "Liquidity scalping", "Short-lookback sweep with a rejection wick",
        setOf(MarketRegime.RANGING, MarketRegime.VOLATILE), scalpRange(5..15, 15..40, 1.0..3.0)
    ),
    VWAP_SCALP(
        Department.SCALPING, "VWAP scalping", "Reversion toward session VWAP after a stretch measured in ATRs",
        setOf(MarketRegime.RANGING), scalpRange(3..8, 15..40, 0.8..2.5)
    ),
    ORDER_FLOW_SCALP(
        Department.SCALPING, "Order-flow scalping", "Candle-derived volume-delta proxy (not tape data) pushing price",
        setOf(MarketRegime.TRENDING, MarketRegime.RANGING, MarketRegime.VOLATILE), scalpRange(3..8, 20..50, 0.3..1.5)
    ),
    MICROSTRUCTURE_SCALP(
        Department.SCALPING, "Microstructure signals", "Range compression followed by expansion that closes at the extreme (candle proxy)",
        setOf(MarketRegime.RANGING, MarketRegime.TRENDING), scalpRange(3..8, 15..40, 0.2..1.0)
    ),

    // ---- Institutional scalpers: read the shared Institutional Market Intelligence (see desk/intel). Order-flow figures are candle proxies. ----
    INST_SWEEP_SCALP(
        Department.SCALPING, "Institutional sweep scalper", "Liquidity sweep with rejection, then a micro BOS/CHoCH confirmed by candle-proxy order flow",
        setOf(MarketRegime.RANGING, MarketRegime.VOLATILE, MarketRegime.TRENDING), scalpRange(3..8, 15..40, 0.05..0.6)
    ),
    INST_ABSORPTION_SCALP(
        Department.SCALPING, "Institutional absorption scalper", "Heavy volume absorbed at a liquidity or value level (candle proxy), entered on a confirming close",
        setOf(MarketRegime.RANGING, MarketRegime.VOLATILE), scalpRange(2..6, 15..40, 0.8..3.0)
    ),
    INST_FVG_SCALP(
        Department.SCALPING, "Institutional FVG scalper", "First retrace into a fresh fair-value gap in the direction of the micro trend and the higher timeframe",
        setOf(MarketRegime.TRENDING, MarketRegime.VOLATILE), scalpRange(2..6, 15..40, 0.1..0.8)
    ),
    INST_DELTA_SCALP(
        Department.SCALPING, "Institutional delta-divergence scalper", "CVD divergence at a local extreme while price is stretched from VWAP (candle proxy)",
        setOf(MarketRegime.RANGING, MarketRegime.VOLATILE), scalpRange(3..8, 15..40, 0.3..2.0)
    ),
    INST_AUCTION_SCALP(
        Department.SCALPING, "Institutional auction scalper", "Reversion to the local volume POC after a persistent stretch, with order-flow confirmation",
        setOf(MarketRegime.RANGING), scalpRange(2..6, 15..40, 0.5..2.0)
    ),

    // ---- Institutional day traders ----
    INST_SESSION_LIQUIDITY(
        Department.DAY_TRADING, "Institutional session-liquidity trader", "Sweep of prior-day or day-level liquidity followed by a structure shift, with the higher timeframe not against it",
        setOf(MarketRegime.TRENDING, MarketRegime.RANGING, MarketRegime.VOLATILE), dayRange(3..12, 13..40, 0.05..0.5)
    ),
    INST_STRUCTURE_OB(
        Department.DAY_TRADING, "Institutional structure trader", "First retest of an order block formed by an impulsive BOS, in the direction of major and higher-timeframe structure",
        setOf(MarketRegime.TRENDING), dayRange(5..12, 20..60, 1.0..3.0)
    ),
    INST_VALUE_AREA(
        Department.DAY_TRADING, "Institutional value-area trader", "Rejection of the prior day's value area edge, or acceptance beyond it with value migrating the same way",
        setOf(MarketRegime.RANGING, MarketRegime.TRENDING), dayRange(3..12, 13..40, 0.0..1.0)
    ),
    INST_VWAP_TREND(
        Department.DAY_TRADING, "Institutional VWAP trend trader", "Pullback to session VWAP on a trend day confirmed by the higher timeframe",
        setOf(MarketRegime.TRENDING), dayRange(6..16, 20..60, 0.1..0.6)
    ),
    INST_REGIME_ADAPTIVE(
        Department.DAY_TRADING, "Institutional regime-adaptive trader", "Continuation breaks in trends, value-edge fades in ranges, expansion breakouts after compression",
        setOf(MarketRegime.TRENDING, MarketRegime.RANGING, MarketRegime.VOLATILE), dayRange(5..12, 20..60, 0.2..1.0)
    )
}

internal object Ind {
    const val DAY_MS = 86_400_000L

    fun ema(x: DoubleArray, p: Int): DoubleArray {
        val out = DoubleArray(x.size)
        if (x.isEmpty()) return out
        val k = 2.0 / (p + 1)
        out[0] = x[0]
        for (i in 1 until x.size) out[i] = x[i] * k + out[i - 1] * (1 - k)
        return out
    }

    fun sma(x: DoubleArray, p: Int): DoubleArray {
        val out = DoubleArray(x.size)
        var sum = 0.0
        for (i in x.indices) {
            sum += x[i]
            if (i >= p) sum -= x[i - p]
            out[i] = sum / min(i + 1, p)
        }
        return out
    }

    fun trueRange(s: Series): DoubleArray = DoubleArray(s.size) { i ->
        if (i == 0) s.h[0] - s.l[0]
        else max(s.h[i] - s.l[i], max(abs(s.h[i] - s.c[i - 1]), abs(s.l[i] - s.c[i - 1])))
    }

    fun atr(s: Series, p: Int): DoubleArray = sma(trueRange(s), p)

    fun rsi(c: DoubleArray, p: Int): DoubleArray {
        val out = DoubleArray(c.size) { 50.0 }
        if (c.size <= p) return out
        var gain = 0.0
        var loss = 0.0
        for (i in 1..p) {
            val d = c[i] - c[i - 1]
            if (d > 0) gain += d else loss -= d
        }
        gain /= p
        loss /= p
        out[p] = if (loss == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + gain / loss)
        for (i in p + 1 until c.size) {
            val d = c[i] - c[i - 1]
            gain = (gain * (p - 1) + max(d, 0.0)) / p
            loss = (loss * (p - 1) + max(-d, 0.0)) / p
            out[i] = if (loss == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + gain / loss)
        }
        return out
    }

    /** Volume-weighted average price that restarts every UTC day. */
    fun sessionVwap(s: Series): DoubleArray {
        val out = DoubleArray(s.size)
        var pv = 0.0
        var vv = 0.0
        for (i in 0 until s.size) {
            if (i == 0 || s.t[i] / DAY_MS != s.t[i - 1] / DAY_MS) {
                pv = 0.0
                vv = 0.0
            }
            val typical = (s.h[i] + s.l[i] + s.c[i]) / 3.0
            pv += typical * s.v[i]
            vv += s.v[i]
            out[i] = if (vv > 0.0) pv / vv else typical
        }
        return out
    }
}

/** Signal builders. Every signal at bar i uses only bars up to i (no look-ahead); +1 long, -1 short, 0 none. */
object StyleSignals {
    fun build(style: AgentStyle, s: Series, p: StyleParams): (Int) -> Int = when (style) {
        AgentStyle.TREND_FOLLOWING -> trendFollowing(s, p)
        AgentStyle.SMC -> smc(s, p)
        AgentStyle.BREAKOUT -> breakout(s, p)
        AgentStyle.SESSION -> session(s, p)
        AgentStyle.PULLBACK -> pullback(s, p)
        AgentStyle.MOMENTUM_SCALP -> momentum(s, p)
        AgentStyle.LIQUIDITY_SCALP -> liquidity(s, p)
        AgentStyle.VWAP_SCALP -> vwap(s, p)
        AgentStyle.ORDER_FLOW_SCALP -> orderFlow(s, p)
        AgentStyle.MICROSTRUCTURE_SCALP -> microstructure(s, p)
        AgentStyle.INST_SWEEP_SCALP, AgentStyle.INST_ABSORPTION_SCALP, AgentStyle.INST_FVG_SCALP,
        AgentStyle.INST_DELTA_SCALP, AgentStyle.INST_AUCTION_SCALP, AgentStyle.INST_SESSION_LIQUIDITY,
        AgentStyle.INST_STRUCTURE_OB, AgentStyle.INST_VALUE_AREA, AgentStyle.INST_VWAP_TREND,
        AgentStyle.INST_REGIME_ADAPTIVE -> InstitutionalSignals.build(style, s, p)
    }

    private fun trendFollowing(s: Series, p: StyleParams): (Int) -> Int {
        val fast = Ind.ema(s.c, p.fast)
        val slow = Ind.ema(s.c, p.slow)
        return { i ->
            if (i < p.slow + 1) 0
            else if (fast[i] > slow[i] && fast[i - 1] <= slow[i - 1]) 1
            else if (fast[i] < slow[i] && fast[i - 1] >= slow[i - 1]) -1
            else 0
        }
    }

    private fun smc(s: Series, p: StyleParams): (Int) -> Int {
        val atr = Ind.atr(s, 14)
        return { i ->
            if (i < p.slow + 2) 0 else {
                var low = Double.POSITIVE_INFINITY
                var high = Double.NEGATIVE_INFINITY
                for (j in i - p.slow until i) {
                    low = min(low, s.l[j])
                    high = max(high, s.h[j])
                }
                val depth = p.thr * atr[i - 1]
                if (s.l[i] < low && low - s.l[i] >= depth && s.c[i] > low && s.c[i] > s.o[i]) 1
                else if (s.h[i] > high && s.h[i] - high >= depth && s.c[i] < high && s.c[i] < s.o[i]) -1
                else 0
            }
        }
    }

    private fun breakout(s: Series, p: StyleParams): (Int) -> Int {
        val tr = Ind.trueRange(s)
        val atr = Ind.atr(s, 14)
        return { i ->
            if (i < p.slow + 2) 0 else {
                var high = Double.NEGATIVE_INFINITY
                var low = Double.POSITIVE_INFINITY
                for (j in i - p.slow until i) {
                    high = max(high, s.h[j])
                    low = min(low, s.l[j])
                }
                val expanded = tr[i] > p.thr * max(atr[i - 1], 1e-12)
                if (s.c[i] > high && expanded) 1 else if (s.c[i] < low && expanded) -1 else 0
            }
        }
    }

    private fun session(s: Series, p: StyleParams): (Int) -> Int {
        val n = s.size
        val dayStart = IntArray(n)
        var start = 0
        for (i in 0 until n) {
            if (i == 0 || s.t[i] / Ind.DAY_MS != s.t[i - 1] / Ind.DAY_MS) start = i
            dayStart[i] = start
        }
        return { i ->
            val k = i - dayStart[i]
            if (k <= p.fast) 0 else {
                var high = Double.NEGATIVE_INFINITY
                var low = Double.POSITIVE_INFINITY
                for (j in dayStart[i] until dayStart[i] + p.fast) {
                    high = max(high, s.h[j])
                    low = min(low, s.l[j])
                }
                val previousInside = s.c[i - 1] <= high && s.c[i - 1] >= low
                if (previousInside && s.c[i] > high) 1 else if (previousInside && s.c[i] < low) -1 else 0
            }
        }
    }

    private fun pullback(s: Series, p: StyleParams): (Int) -> Int {
        val trend = Ind.ema(s.c, p.slow)
        val rsi = Ind.rsi(s.c, max(2, p.fast))
        return { i ->
            if (i < p.slow + 2) 0 else {
                val up = trend[i] > trend[i - 2]
                val down = trend[i] < trend[i - 2]
                if (up && s.c[i] > trend[i] && rsi[i - 1] < p.thr && rsi[i] > rsi[i - 1]) 1
                else if (down && s.c[i] < trend[i] && rsi[i - 1] > 100.0 - p.thr && rsi[i] < rsi[i - 1]) -1
                else 0
            }
        }
    }

    private fun momentum(s: Series, p: StyleParams): (Int) -> Int {
        val atr = Ind.atr(s, 14)
        val volAvg = Ind.sma(s.v, p.slow)
        return { i ->
            if (i < max(p.fast, p.slow) + 1) 0 else {
                val move = s.c[i] - s.c[i - p.fast]
                val threshold = p.thr * atr[i]
                val volumeOk = s.v[i] >= volAvg[i - 1]
                if (move > threshold && s.c[i] > s.o[i] && volumeOk) 1
                else if (move < -threshold && s.c[i] < s.o[i] && volumeOk) -1
                else 0
            }
        }
    }

    private fun liquidity(s: Series, p: StyleParams): (Int) -> Int = { i ->
        if (i < p.fast + 2) 0 else {
            var low = Double.POSITIVE_INFINITY
            var high = Double.NEGATIVE_INFINITY
            for (j in i - p.fast until i) {
                low = min(low, s.l[j])
                high = max(high, s.h[j])
            }
            val body = max(abs(s.c[i] - s.o[i]), 1e-12)
            val lowerWick = min(s.o[i], s.c[i]) - s.l[i]
            val upperWick = s.h[i] - max(s.o[i], s.c[i])
            if (s.l[i] < low && s.c[i] > low && lowerWick > p.thr * body) 1
            else if (s.h[i] > high && s.c[i] < high && upperWick > p.thr * body) -1
            else 0
        }
    }

    private fun vwap(s: Series, p: StyleParams): (Int) -> Int {
        val atr = Ind.atr(s, 14)
        val vw = Ind.sessionVwap(s)
        return { i ->
            if (i < p.slow) 0 else {
                val dev = (s.c[i] - vw[i]) / max(atr[i], 1e-12)
                if (dev < -p.thr && s.c[i] > s.o[i]) 1 else if (dev > p.thr && s.c[i] < s.o[i]) -1 else 0
            }
        }
    }

    private fun orderFlow(s: Series, p: StyleParams): (Int) -> Int {
        val n = s.size
        val delta = DoubleArray(n) { i ->
            val range = s.h[i] - s.l[i]
            if (range > 0.0) s.v[i] * ((s.c[i] - s.l[i]) - (s.h[i] - s.c[i])) / range else 0.0
        }
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + delta[i]
        return { i ->
            if (i < p.slow + p.fast) 0 else {
                var mean = 0.0
                for (j in i - p.slow + 1..i) mean += delta[j]
                mean /= p.slow
                var variance = 0.0
                for (j in i - p.slow + 1..i) variance += (delta[j] - mean) * (delta[j] - mean)
                val sd = sqrt(variance / p.slow)
                val cumulative = prefix[i + 1] - prefix[i + 1 - p.fast]
                val bar = p.thr * sd * sqrt(p.fast.toDouble())
                if (sd > 0.0 && cumulative > bar && s.c[i] > s.o[i]) 1
                else if (sd > 0.0 && cumulative < -bar && s.c[i] < s.o[i]) -1
                else 0
            }
        }
    }

    private fun microstructure(s: Series, p: StyleParams): (Int) -> Int {
        val tr = Ind.trueRange(s)
        val atr = Ind.atr(s, 14)
        return { i ->
            if (i < p.slow + 2) 0 else {
                val base = max(atr[i - 1], 1e-12)
                val compressed = tr[i - 1] < 0.7 * base
                val expanded = tr[i] > (1.0 + p.thr) * base
                val range = s.h[i] - s.l[i]
                val location = if (range > 0.0) (s.c[i] - s.l[i]) / range else 0.5
                if (compressed && expanded && location >= 0.7) 1
                else if (compressed && expanded && location <= 0.3) -1
                else 0
            }
        }
    }
}
