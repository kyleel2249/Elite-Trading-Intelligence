package com.scalper.bot.trading

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * "The Magic Lines" for the Day Trading squad (owned by Vega). [s] holds CLOSED 15m candles only, oldest first.
 *
 * The method, long shown (the short side is the mirror image):
 *  1. On the 1h chart mark the previous swing high and swing low, plus the next swing high above and the next swing low
 *     below them. Those are four lines: two upper lines and two lower lines. They are rebuilt from the completed 1h
 *     candles (resampled from the 15m series), so a pivot is only used once three later hours have closed.
 *  2. The lines say who is in control. Price at the lower lines: only buys, target the upper lines. Price at the upper
 *     lines: only sells, target the lower lines. Price in the middle: no trade.
 *  3. On the 15m chart wait for confirmation instead of guessing: a candle that closes green around a lower line (the
 *     first green candle), then a following candle that trades above the high of that first green candle is the entry.
 *  4. The stop goes just underneath the first green candle (and the line it tested); the target is the opposite line.
 *
 * Only closed candles are used, so the entry candle must also CLOSE beyond the first candle's extreme. Pure Kotlin, no
 * look-ahead: every value uses only bars up to and including the last closed candle.
 */
object MagicLinesStrategy {
    const val TAG = "magic_lines"
    /** 300 closed 15m candles = 75 hours, enough for the 1h pivots. */
    const val MIN_BARS = 300
    const val MIN_HOURS = 40
    const val ATR_PERIOD = 14
    /** Completed 1h candles needed on each side of a pivot. */
    const val PIVOT = 3
    /** How far (15m ATR) a candle may stop short of, or pierce, a line and still count as touching it. */
    const val TOUCH_TOL_ATR = 0.25
    /** Price must sit in the outer share of the span between the two inner lines; the middle is no-trade. */
    const val ZONE_SHARE = 0.30
    /** The two inner lines must be at least this many 15m ATR apart, otherwise the range is chop. */
    const val MIN_SPAN_ATR = 3.0
    /** The first candle must close within this many ATR of the line it tested. */
    const val MAX_CLOSE_ATR = 1.5
    /** Distance (15m ATR) between two lines for the outer one to count as "the next" line. */
    const val MIN_LINE_GAP_ATR = 0.5
    const val MIN_SL = 0.40
    const val MAX_SL = 2.0
    const val MIN_RR = 1.8
    const val MAX_RR = 5.0
    const val SCORE_BASE = 68
    private const val HOUR_MS = 3_600_000L
    private const val BARS_PER_HOUR = 4

    private fun f(v: Double) = String.format(Locale.US, "%.2f", v)

    /** The four lines. The second line on a side is null when there is no earlier, more extreme swing to use. */
    class Lines(val upper1: Double, val upper2: Double?, val lower1: Double, val lower2: Double?)

    private class Hour(var h: Double, var l: Double)

    /** Completed 1h candles (four 15m bars each); the hour still forming is left out. */
    private fun hours(s: Series): List<Hour> {
        val out = ArrayList<Hour>()
        var cur: Hour? = null
        var key = Long.MIN_VALUE
        var n = 0
        for (i in 0 until s.size) {
            val k = s.t[i] / HOUR_MS
            if (k != key) {
                val done = cur
                if (done != null && n == BARS_PER_HOUR) out += done
                key = k
                n = 0
                cur = Hour(s.h[i], s.l[i])
            } else {
                val h = cur ?: continue
                h.h = max(h.h, s.h[i])
                h.l = min(h.l, s.l[i])
            }
            n++
        }
        val tail = cur
        if (tail != null && n == BARS_PER_HOUR) out += tail
        return out
    }

    private fun pivots(hours: List<Hour>, highs: Boolean): List<Double> {
        val out = ArrayList<Double>()
        for (i in PIVOT until hours.size - PIVOT) {
            val x = if (highs) hours[i].h else hours[i].l
            var ok = true
            for (k in 1..PIVOT) {
                val left = if (highs) hours[i - k].h else hours[i - k].l
                val right = if (highs) hours[i + k].h else hours[i + k].l
                val good = if (highs) (x > left && x >= right) else (x < left && x <= right)
                if (!good) { ok = false; break }
            }
            if (ok) out += x
        }
        return out
    }

    /** The four 1h lines, or null until there are enough completed hours with a confirmed swing high and swing low. */
    fun lines(s: Series, atr15: Double): Lines? {
        val hs = hours(s)
        if (hs.size < MIN_HOURS) return null
        val ph = pivots(hs, true)
        val pl = pivots(hs, false)
        if (ph.isEmpty() || pl.isEmpty()) return null
        val u1 = ph.last()
        val l1 = pl.last()
        val u2 = ph.dropLast(1).lastOrNull { it > u1 + MIN_LINE_GAP_ATR * atr15 }
        val l2 = pl.dropLast(1).lastOrNull { it < l1 - MIN_LINE_GAP_ATR * atr15 }
        return Lines(u1, u2, l1, l2)
    }

    fun evaluate(s: Series, paused: Set<String> = emptySet()): DeptDecision {
        if (TAG in paused) return DeptDecision(null, "magic lines is paused")
        if (s.size < MIN_BARS) return DeptDecision(null, "needs $MIN_BARS closed 15m candles, have ${s.size}")
        val atr = Indicators.atr(s.h, s.l, s.c, ATR_PERIOD)
        val last = s.size - 1
        val a = atr[last]
        if (a.isNaN() || a <= 0.0) return DeptDecision(null, "no volatility reading yet")
        val ln = lines(s, a) ?: return DeptDecision(null, "not enough 1h swing structure for the four lines")
        val span = ln.upper1 - ln.lower1
        if (span < MIN_SPAN_ATR * a) return DeptDecision(null, "the inner 1h lines are only ${f(span / a)} ATR apart; no range to trade")
        val conf = last - 1
        val price = s.c[last]
        val tol = TOUCH_TOL_ATR * a
        var why = "price is in the middle of the lines; no trade"

        for (dir in intArrayOf(1, -1)) {
            val inBand = if (dir > 0) price <= ln.lower1 + ZONE_SHARE * span else price >= ln.upper1 - ZONE_SHARE * span
            if (!inBand) continue
            val side = if (dir > 0) "lower" else "upper"
            val near = if (dir > 0) listOfNotNull(ln.lower1, ln.lower2) else listOfNotNull(ln.upper1, ln.upper2)
            val far = if (dir > 0) ln.upper1 else ln.lower1
            why = "price is at the $side lines; waiting for the first ${if (dir > 0) "green" else "red"} confirmation candle"
            if ((s.c[conf] - s.o[conf]) * dir <= 0.0) continue

            // The first confirmation candle: the line was reached in the last three candles and this candle closed back on the right side of it.
            val w0 = conf - 2
            var winLow = Double.POSITIVE_INFINITY
            var winHigh = Double.NEGATIVE_INFINITY
            var closeLow = Double.POSITIVE_INFINITY
            var closeHigh = Double.NEGATIVE_INFINITY
            for (i in w0..conf) {
                winLow = min(winLow, s.l[i]); winHigh = max(winHigh, s.h[i])
                closeLow = min(closeLow, s.c[i]); closeHigh = max(closeHigh, s.c[i])
            }
            var line = Double.NaN
            var lineDist = Double.POSITIVE_INFINITY
            for (candidate in near) {
                val touched = if (dir > 0) winLow <= candidate + tol else winHigh >= candidate - tol
                val dist = (s.c[conf] - candidate) * dir
                if (!touched || dist <= 0.0 || dist > MAX_CLOSE_ATR * a) continue
                if (dist < lineDist) { line = candidate; lineDist = dist }
            }
            if (line.isNaN()) { why = "no candle has closed ${if (dir > 0) "green above" else "red below"} a $side line yet"; continue }
            // Price that has closed far through the outermost line has broken the range instead of bouncing from it.
            val outer = near.reduce { x, y -> if (dir > 0) min(x, y) else max(x, y) }
            if (dir > 0 && closeLow < outer - a) { why = "price closed through the lower lines; no bounce to trade"; continue }
            if (dir < 0 && closeHigh > outer + a) { why = "price closed through the upper lines; no rejection to trade"; continue }

            // Entry: the next candle trades beyond the first candle's extreme; on closed bars it must also close beyond it.
            val trigger = (s.c[last] - s.o[last]) * dir > 0.0 &&
                (if (dir > 0) (s.h[last] > s.h[conf] && s.c[last] > s.h[conf]) else (s.l[last] < s.l[conf] && s.c[last] < s.l[conf]))
            if (!trigger) { why = "first confirmation candle is in; waiting for the next candle to ${if (dir > 0) "close above its high" else "close below its low"}"; continue }

            // Stop just beyond the first candle and the line it tested; target the opposite line.
            var anchor = if (dir > 0) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY
            for (i in w0..last) anchor = if (dir > 0) min(anchor, s.l[i]) else max(anchor, s.h[i])
            val structural = (price - (anchor - dir * 0.1 * a)) * dir / price * 100.0
            if (structural > MAX_SL) { why = "structural stop ${f(structural)}% exceeds ${f(MAX_SL)}%"; continue }
            val sl = max(structural, MIN_SL)
            val linePct = (far - price) * dir / price * 100.0
            if (linePct < sl * MIN_RR) { why = "the opposite line is only ${f(linePct / sl)}R away (needs ${f(MIN_RR)}R)"; continue }
            val capped = linePct > sl * MAX_RR
            val tp = min(linePct, sl * MAX_RR)

            val tags = arrayListOf(TAG, "line_touch", "confirmation_candle")
            val swept = if (dir > 0) winLow < line else winHigh > line
            val reasons = arrayListOf(
                "1h lines: upper ${f(ln.upper1)}${ln.upper2?.let { " / " + f(it) } ?: ""}, lower ${f(ln.lower1)}${ln.lower2?.let { " / " + f(it) } ?: ""}",
                "price is at the $side lines, so only ${if (dir > 0) "buys" else "sells"} are considered",
                "first ${if (dir > 0) "green" else "red"} candle closed ${f(lineDist / a)} ATR ${if (dir > 0) "above" else "below"} the ${f(line)} line",
                "next candle closed beyond that candle's ${if (dir > 0) "high" else "low"}: entry confirmed",
                "stop just ${if (dir > 0) "underneath" else "above"} the candle and the line; target is the ${if (dir > 0) "upper" else "lower"} line ${f(far)}" +
                    if (capped) " (capped at ${f(MAX_RR)}R)" else ""
            )
            var score = SCORE_BASE
            if (swept) { score += 7; tags += "sweep_reclaim"; reasons += "the line was pierced and reclaimed (liquidity sweep)" }
            if (line != near[0]) { score += 3; tags += "second_line"; reasons += "it was the outer (second) line that held" }
            val from = max(0, conf - 20)
            val avgVol = (from until conf).map { s.v[it] }.average()
            if (!avgVol.isNaN() && avgVol > 0.0 && s.v[last] >= 1.2 * avgVol) { score += 6; tags += "volume_confirmed"; reasons += "entry candle volume ${f(s.v[last] / avgVol)}x average" }
            if (tp / sl >= 3.0) score += 3
            return DeptDecision(DeptSignal(TradingDept.DAY, dir, score.coerceAtMost(95), tp, sl, s.t[last], tags, reasons), "signal")
        }
        return DeptDecision(null, why)
    }
}
