package com.scalper.bot.trading

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Break-and-retest strategy for the Day Trading squad. [s] holds CLOSED 15m candles only, oldest first.
 *
 * Steps (long shown; short is the mirror image):
 *  1. A strong move up (impulse leg) ends in a consolidation range; its highest high is the resistance zone.
 *  2. A 15m candle must CLOSE above the zone (breakout filter: wicks alone never count).
 *  3. The entry is not taken on the break. Price must come back to the broken zone (retest).
 *  4. Retest filter: if price returns deeply into the original range, or closes back inside it, the breakout has failed.
 *  5. Entry is signalled on the last closed candle once it rejects the zone (bullish rejection) and closes back above it.
 *  Trend filter: the completed 1h candles (resampled from the 15m series) must trend the same way (EMA20/EMA50 and close).
 *
 * Pure Kotlin, no look-ahead: every value uses only bars up to and including the last closed candle.
 */
object BreakRetestStrategy {
    const val TAG = "break_retest"
    const val MIN_BARS = 260
    const val ATR_PERIOD = 14
    /** Candles that form the consolidation zone before the breakout candle. */
    const val ZONE_BARS = 12
    /** Candles of the impulse leg that ends where the consolidation starts. */
    const val IMPULSE_BARS = 12
    const val MIN_IMPULSE_ATR = 1.5
    const val MIN_ZONE_ATR = 0.8
    const val MAX_ZONE_ATR = 4.0
    /** The zone edge must have been tested at least this many times (highs within the touch tolerance of resistance). */
    const val MIN_ZONE_TOUCHES = 2
    /** A consolidation does not drift: last-4 vs first-4 average close may differ by at most this share of the range. */
    const val MAX_ZONE_DRIFT = 0.40
    /** The breakout candle must close at least this far (in ATR) beyond the zone. */
    const val BREAK_BUFFER_ATR = 0.10
    /** The breakout may be at most this many closed candles old (24 x 15m = 6 hours). */
    const val MAX_AGE = 24
    const val TOUCH_TOL_ATR = 0.25
    /** Share of the original range that a retest wick may penetrate before the setup is rejected. */
    const val MAX_RETEST_DEPTH = 0.50
    const val MIN_WICK_SHARE = 0.35
    const val MIN_CLOSE_LOCATION = 0.60
    const val MIN_SL = 0.40
    const val MAX_SL = 2.0
    const val RR = 2.0
    const val SCORE_BASE = 70
    /** 1h candles needed before the EMA50 trend filter is meaningful. */
    const val MIN_HOURS = 55
    private const val HOUR_MS = 3_600_000L
    private const val BARS_PER_HOUR = 4

    private fun f(v: Double) = String.format(Locale.US, "%.2f", v)

    /** +1 / -1 from the completed 1h candles (EMA20 vs EMA50 and close vs EMA50), 0 when flat or not enough history. */
    fun hourlyTrend(s: Series): Int {
        val closes = ArrayList<Double>()
        var key = Long.MIN_VALUE
        var n = 0
        var lastClose = 0.0
        for (i in 0 until s.size) {
            val k = s.t[i] / HOUR_MS
            if (k != key) {
                if (n == BARS_PER_HOUR) closes += lastClose
                key = k
                n = 0
            }
            n++
            lastClose = s.c[i]
        }
        if (n == BARS_PER_HOUR) closes += lastClose
        if (closes.size < MIN_HOURS) return 0
        val c = closes.toDoubleArray()
        val e20 = Indicators.ema(c, 20)
        val e50 = Indicators.ema(c, 50)
        val i = c.size - 1
        if (e20[i].isNaN() || e50[i].isNaN()) return 0
        return when {
            e20[i] > e50[i] && c[i] > e50[i] -> 1
            e20[i] < e50[i] && c[i] < e50[i] -> -1
            else -> 0
        }
    }

    fun evaluate(s: Series, paused: Set<String> = emptySet()): DeptDecision {
        if (TAG in paused) return DeptDecision(null, "break-retest is paused")
        if (s.size < MIN_BARS) return DeptDecision(null, "needs $MIN_BARS closed 15m candles, have ${s.size}")
        val dir = hourlyTrend(s)
        if (dir == 0) return DeptDecision(null, "1h trend filter: no clear trend")
        val atr = Indicators.atr(s.h, s.l, s.c, ATR_PERIOD)
        val last = s.size - 1
        val word = if (dir > 0) "bullish" else "bearish"
        val level0 = last - MAX_AGE
        val lowest = max(ZONE_BARS + IMPULSE_BARS + 1, level0)

        var why = "no $word break-and-retest in the last $MAX_AGE candles"
        for (b in last - 1 downTo lowest) {
            val a = atr[b]
            if (a.isNaN() || a <= 0.0) continue
            val zs = b - ZONE_BARS
            var hi = Double.NEGATIVE_INFINITY
            var lo = Double.POSITIVE_INFINITY
            for (k in zs until b) { hi = max(hi, s.h[k]); lo = min(lo, s.l[k]) }
            val height = hi - lo
            if (height < MIN_ZONE_ATR * a || height > MAX_ZONE_ATR * a) continue
            val level = if (dir > 0) hi else lo

            // A real zone is tested more than once and is sideways; a staircase of higher highs is not a consolidation.
            var touches = 0
            for (k in zs until b) if (if (dir > 0) s.h[k] >= level - TOUCH_TOL_ATR * a else s.l[k] <= level + TOUCH_TOL_ATR * a) touches++
            if (touches < MIN_ZONE_TOUCHES) continue
            var early = 0.0
            var late = 0.0
            for (k in 0 until 4) { early += s.c[zs + k]; late += s.c[b - 1 - k] }
            if (Math.abs(late - early) / 4.0 > MAX_ZONE_DRIFT * height) continue

            // Breakout filter: a decisive CLOSE outside the zone, in the trade direction.
            if ((s.c[b] - level) * dir < BREAK_BUFFER_ATR * a) continue
            if ((s.c[b] - s.o[b]) * dir <= 0.0) continue

            // Strong prior move into the zone.
            val impulse = (s.c[zs - 1] - s.c[zs - 1 - IMPULSE_BARS]) * dir
            if (impulse < MIN_IMPULSE_ATR * a) continue

            // Retest filter: no close back inside the range and no deep return into it.
            var anchor = if (dir > 0) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY
            var deepest = 0.0
            var failed = false
            for (k in b + 1..last) {
                if ((s.c[k] - level) * dir <= 0.0) { failed = true; why = "breakout failed: price closed back inside the range"; break }
                val pen = if (dir > 0) level - s.l[k] else s.h[k] - level
                if (pen > MAX_RETEST_DEPTH * height) { failed = true; why = "retest too deep (${f(pen / height * 100)}% of the original range)"; break }
                deepest = max(deepest, pen)
                anchor = if (dir > 0) min(anchor, s.l[k]) else max(anchor, s.h[k])
            }
            if (failed) continue

            // Rejection candle on the last closed bar.
            val range = s.h[last] - s.l[last]
            if (range <= 0.0) continue
            val tol = TOUCH_TOL_ATR * a
            fun touched(k: Int) = if (dir > 0) s.l[k] <= level + tol else s.h[k] >= level - tol
            val touchLast = touched(last)
            val touchPrev = last - 1 > b && touched(last - 1)
            if (!touchLast && !touchPrev) { why = "waiting for price to return to the broken zone"; continue }
            val body = (s.c[last] - s.o[last]) * dir
            val wick = if (dir > 0) min(s.o[last], s.c[last]) - s.l[last] else s.h[last] - max(s.o[last], s.c[last])
            val wickShare = wick / range
            val closeLoc = if (dir > 0) (s.c[last] - s.l[last]) / range else (s.h[last] - s.c[last]) / range
            val engulf = touchPrev && (if (dir > 0) s.c[last] > s.h[last - 1] else s.c[last] < s.l[last - 1])
            val rejected = body > 0.0 && closeLoc >= MIN_CLOSE_LOCATION &&
                ((touchLast && wickShare >= MIN_WICK_SHARE) || engulf)
            if (!rejected) { why = "retest has no ${if (dir > 0) "bullish" else "bearish"} rejection candle yet"; continue }

            val price = s.c[last]
            val structural = (price - (anchor - dir * 0.25 * a)) * dir / price * 100.0
            if (structural > MAX_SL) { why = "structural stop ${f(structural)}% exceeds ${f(MAX_SL)}%"; continue }
            val sl = max(structural, MIN_SL)
            val tp = sl * RR

            val tags = arrayListOf(TAG, "htf_bias", "close_breakout", "rejection_candle")
            val reasons = arrayListOf(
                "1h trend filter: $word",
                "strong ${if (dir > 0) "up" else "down"} move (${f(impulse / a)} ATR) into a ${f(height / a)} ATR consolidation",
                "15m candle CLOSED ${f((s.c[b] - level) * dir / a)} ATR ${if (dir > 0) "above resistance" else "below support"} (${last - b} candle(s) ago); wicks do not count",
                "retest of the broken zone held (deepest ${f(deepest / height * 100)}% of the original range, limit ${f(MAX_RETEST_DEPTH * 100)}%)",
                "$word rejection candle closed back ${if (dir > 0) "above" else "below"} the zone; target is ${f(RR)}R"
            )
            var score = SCORE_BASE
            if (deepest <= 0.25 * height) { score += 5; tags += "shallow_retest" }
            if (impulse >= 3.0 * a) score += 5
            if (wickShare >= 0.5) score += 5
            val from = max(0, b - 20)
            val avgVol = (from until b).map { s.v[it] }.average()
            if (!avgVol.isNaN() && avgVol > 0.0 && s.v[b] >= 1.2 * avgVol) { score += 8; tags += "volume_confirmed"; reasons += "breakout candle volume ${f(s.v[b] / avgVol)}x average" }
            return DeptDecision(DeptSignal(TradingDept.DAY, dir, score.coerceAtMost(95), tp, sl, s.t[last], tags, reasons), "signal")
        }
        return DeptDecision(null, why)
    }
}
