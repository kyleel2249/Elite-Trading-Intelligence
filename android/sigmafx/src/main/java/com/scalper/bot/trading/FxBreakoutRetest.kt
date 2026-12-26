package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** How an agent's price series is built from a second (FX) series. */
enum class CrossOp { NONE, DIVIDE, MULTIPLY }

/**
 * The FX break-and-retest agent registry. Sigmael Auto Trade trades a single instrument, the Bitget GBPUSDUSDT perpetual, so the
 * registry holds one direct agent. Synthetic crosses and every other pair were removed; [CrossOp] and [fxPair] stay so the
 * agent shape is unchanged.
 *
 *   GBPUSD   Bitget GBPUSDUSDT                 orders GBPUSDUSDT
 */
enum class RetestAgent(
    val id: String,
    val symbol: String,
    /** The Bitget contract the agent reads, and orders when [ordersContract] is true. */
    val contract: String,
    val op: CrossOp,
    /** The spot rate a cross depends on, or null when Bitget alone is enough. */
    val fxPair: String?
) {
    GBPUSD("fx-gbpusd", "GBPUSD", "GBPUSDUSDT", CrossOp.NONE, null);

    val isCross: Boolean get() = op != CrossOp.NONE
    val ordersContract: Boolean get() = !isCross
}

/**
 * Owner decision: the retest agents order on Live. The strategy has not been validated on forex; each agent's
 * own Live switch limits it, and setting [LIVE_ORDERS] to false disables all of them.
 */
object RetestPolicy {
    const val LIVE_ORDERS = true
    const val LIVE_REFUSAL = "FX retest agents are switched off; no Live order was sent."
}

data class RetestParams(
    val zoneBars: Int = 12,
    val impulseBars: Int = 12,
    val atrPeriod: Int = 14,
    val emaFast: Int = 50,
    val emaSlow: Int = 200,
    val minImpulseAtr: Double = 1.5,
    val maxZoneAtr: Double = 3.5,
    val breakoutBufferAtr: Double = 0.05,
    val minBreakoutBodyRatio: Double = 0.4,
    /** Retest filter: deepest allowed return into the range, as a fraction of its height. */
    val maxRetestPenetration: Double = 0.5,
    val retestToleranceAtr: Double = 0.35,
    val minRejectionWick: Double = 0.25,
    val maxWaitBars: Int = 32,
    val rewardRisk: Double = 1.5,
    val stopBufferAtr: Double = 0.2,
    val replayBars: Int = 120
)

data class RetestZone(val low: Double, val high: Double) { val width: Double get() = high - low }

data class RetestSignal(
    val direction: Int,
    val entry: Double,
    val stop: Double,
    val target: Double,
    val atr: Double,
    val zone: RetestZone,
    val barT: Long,
    val breakoutT: Long,
    val ictFib: IctFibEvidence? = null
) {
    val side: String get() = if (direction > 0) "LONG" else "SHORT"
    val slPercent: Double get() = abs(entry - stop) / entry * 100.0
    val tpPercent: Double get() = abs(target - entry) / entry * 100.0
}

/** [phase] is one of SIGNAL, WAIT_RETEST, SCANNING, BLOCKED. */
data class RetestDecision(val signal: RetestSignal?, val phase: String, val note: String)

/**
 * Break-and-retest on closed 15m candles with a closed-1h EMA trend filter. Stateless: the recent bars are replayed on every
 * call, so a missed scan or an app restart cannot lose or duplicate the breakout -> retest progression. Pure Kotlin.
 * The server keeps a matching implementation in backend/functions/_lib/fx-break-retest.js.
 */
object FxBreakoutRetest {
    private const val M15 = 900_000L
    private const val H1 = 3_600_000L

    private class Setup(val dir: Int, val zone: RetestZone, val atr: Double, val bar: Int)

    fun evaluate(m15: Series, h1: Series, p: RetestParams = RetestParams()): RetestDecision {
        val n = m15.size
        val first = max(p.zoneBars + p.impulseBars, p.atrPeriod + 1)
        if (n <= first || h1.size <= p.emaSlow) return RetestDecision(null, "BLOCKED", "insufficient_history")

        val fast = ema(h1.c, p.emaFast)
        val slow = ema(h1.c, p.emaSlow)
        var hour = -1
        fun trendAt(i: Int): Int {
            // Only hourly candles that had closed when 15m bar i closed: no look-ahead.
            val closeT = m15.t[i] + M15
            while (hour + 1 < h1.size && h1.t[hour + 1] + H1 <= closeT) hour++
            if (hour < p.emaSlow - 1) return 0
            val c = h1.c[hour]
            return when {
                c > fast[hour] && fast[hour] > slow[hour] -> 1
                c < fast[hour] && fast[hour] < slow[hour] -> -1
                else -> 0
            }
        }

        var setup: Setup? = null
        var note = "no_confirmed_breakout"
        for (i in max(first, n - p.replayBars) until n) {
            val trend = trendAt(i)
            val active = setup
            if (active == null) {
                val found = breakout(m15, i, trend, p)
                if (found != null) {
                    setup = found
                    note = "confirmed_15m_close_outside_zone_wait_for_retest"
                } else note = if (trend == 0) "hourly_trend_not_aligned" else "no_confirmed_breakout"
                continue
            }
            val d = active.dir
            val z = active.zone
            val edge = if (d > 0) z.high else z.low
            val extreme = if (d > 0) m15.l[i] else m15.h[i]
            val depth = (edge - extreme) * d / max(z.width, active.atr * 0.01)
            when {
                trend != d -> { setup = null; note = "trend_filter_no_longer_aligned" }
                depth > p.maxRetestPenetration -> { setup = null; note = "retest_penetrated_too_deep_into_original_range" }
                i - active.bar > p.maxWaitBars -> { setup = null; note = "retest_window_expired" }
                (extreme - edge) * d > active.atr * p.retestToleranceAtr -> note = "waiting_for_zone_retest"
                !rejects(m15, i, d, edge, p) -> note = "retest_seen_waiting_for_rejection_confirmation"
                else -> {
                    setup = null
                    note = "breakout_retest_rejection_confirmed"
                    if (i == n - 1) {
                        val entry = m15.c[i]
                        val anchor = if (d > 0) min(m15.l[i], edge) else max(m15.h[i], edge)
                        val stop = anchor - d * active.atr * p.stopBufferAtr
                        val risk = (entry - stop) * d
                        if (risk > 0.0) {
                            val signal = RetestSignal(d, entry, stop, entry + d * risk * p.rewardRisk, active.atr, z, m15.t[i], m15.t[active.bar], IctFibonacciConfluence.evaluate(m15, d))
                            return RetestDecision(signal, "SIGNAL", note)
                        }
                        note = "invalid_structural_stop"
                    } else note = "last_setup_already_triggered"
                }
            }
        }
        val waiting = setup
        return if (waiting != null) RetestDecision(null, "WAIT_RETEST", "${if (waiting.dir > 0) "long" else "short"}: $note")
        else RetestDecision(null, "SCANNING", note)
    }

    /** Impulse, then consolidation, then a candle that CLOSES beyond the zone with a real body. Wicks never count. */
    private fun breakout(s: Series, i: Int, trend: Int, p: RetestParams): Setup? {
        if (trend == 0) return null
        val atr = atr(s, i, p.atrPeriod)
        if (!(atr > 0.0)) return null
        val zoneStart = i - p.zoneBars
        var hi = s.h[zoneStart]
        var lo = s.l[zoneStart]
        for (k in zoneStart until i) { hi = max(hi, s.h[k]); lo = min(lo, s.l[k]) }
        if (!(hi > lo) || hi - lo > atr * p.maxZoneAtr) return null
        val move = (s.c[zoneStart - 1] - s.o[zoneStart - p.impulseBars]) * trend
        if (move < atr * p.minImpulseAtr) return null
        val range = max(s.h[i] - s.l[i], 1e-12)
        if ((s.c[i] - s.o[i]) * trend <= 0.0 || abs(s.c[i] - s.o[i]) / range < p.minBreakoutBodyRatio) return null
        val edge = if (trend > 0) hi else lo
        if ((s.c[i] - edge) * trend <= atr * p.breakoutBufferAtr) return null
        return Setup(trend, RetestZone(lo, hi), atr, i)
    }

    /** A candle in the breakout direction, closing outside the zone, with a rejection wick or engulfing the prior body. */
    private fun rejects(s: Series, i: Int, d: Int, edge: Double, p: RetestParams): Boolean {
        val o = s.o[i]
        val c = s.c[i]
        if ((c - o) * d <= 0.0 || (c - edge) * d <= 0.0) return false
        val range = max(s.h[i] - s.l[i], 1e-12)
        val wick = if (d > 0) min(o, c) - s.l[i] else s.h[i] - max(o, c)
        val engulfs = (s.c[i - 1] - s.o[i - 1]) * d < 0.0 && (c - s.o[i - 1]) * d >= 0.0 && (o - s.c[i - 1]) * d <= 0.0
        return wick / range >= p.minRejectionWick || engulfs
    }

    /** Mean true range of the [period] bars before bar [i]. */
    private fun atr(s: Series, i: Int, period: Int): Double {
        var sum = 0.0
        for (k in i - period until i) {
            sum += maxOf(s.h[k] - s.l[k], abs(s.h[k] - s.c[k - 1]), abs(s.l[k] - s.c[k - 1]))
        }
        return sum / period
    }

    private fun ema(v: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(v.size) { Double.NaN }
        var e = 0.0
        for (k in 0 until period) e += v[k]
        e /= period
        out[period - 1] = e
        val a = 2.0 / (period + 1)
        for (k in period until v.size) { e = v[k] * a + e * (1 - a); out[k] = e }
        return out
    }

    /**
     * Synthetic cross candles, matched by open time. Open and close are exact ratios; high and low use the FX candle's
     * mid price, because the intrabar timing of the two feeds is unknown.
     */
    fun cross(base: Series, fx: Series, op: CrossOp): Series {
        if (op == CrossOp.NONE) return base
        val index = HashMap<Long, Int>()
        for (k in 0 until fx.size) index[fx.t[k]] = k
        val rows = (0 until base.size).mapNotNull { g -> index[base.t[g]]?.let { g to it } }
            .filter { (_, f) -> fx.o[f] > 0.0 && fx.c[f] > 0.0 }
        fun mix(a: Double, b: Double) = if (op == CrossOp.DIVIDE) a / b else a * b
        val t = LongArray(rows.size)
        val o = DoubleArray(rows.size)
        val h = DoubleArray(rows.size)
        val l = DoubleArray(rows.size)
        val c = DoubleArray(rows.size)
        val v = DoubleArray(rows.size)
        rows.forEachIndexed { k, (g, f) ->
            val mid = (fx.o[f] + fx.c[f]) / 2.0
            t[k] = base.t[g]
            o[k] = mix(base.o[g], fx.o[f])
            c[k] = mix(base.c[g], fx.c[f])
            h[k] = maxOf(o[k], c[k], mix(base.h[g], mid))
            l[k] = minOf(o[k], c[k], mix(base.l[g], mid))
            v[k] = base.v[g]
        }
        return Series(t, o, h, l, c, v)
    }
}
