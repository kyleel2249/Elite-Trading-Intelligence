package com.scalper.bot.desk.intel

import com.scalper.bot.desk.Ind
import com.scalper.bot.strategy.Series
import kotlin.math.max
import kotlin.math.min

/**
 * Liquidity map, one value per bar, causal.
 * sweep: +1 sell-side liquidity taken and rejected (bullish), -1 buy-side taken and rejected (bearish).
 * A pool is a swing high/low (buy-side above price, sell-side below); equal highs/lows merge into one pool with a touch count.
 * Prior-day high/low are seeded as day-level pools. A pool that price closes through is a break, not a sweep.
 */
class Liquidity(
    val sweep: IntArray,
    val sweepDepthAtr: DoubleArray,
    val sweepLevel: DoubleArray,
    val sweepTouches: IntArray,
    val sweepDay: BooleanArray,
    /** Sweep whose wick took at least half of the candle range: a stop run. */
    val stopRun: IntArray,
    /** Minor-swing trap against the prevailing trend; the sign is the expected continuation. */
    val inducement: IntArray,
    val buyPool: DoubleArray,
    val buyTouches: IntArray,
    val sellPool: DoubleArray,
    val sellTouches: IntArray,
    /** Near edge of the closest unfilled gap (liquidity void) above / below the close. */
    val voidAbove: DoubleArray,
    val voidBelow: DoubleArray
)

object LiquidityEngine {
    const val EQUAL_TOLERANCE_ATR = 0.15
    const val MIN_SWEEP_ATR = 0.02
    const val DAY_POOL_TOUCHES = 3
    const val VOID_MIN_ATR = 0.5
    private const val POOL_MAX_AGE = 500
    private const val MAX_POOLS = 40
    private const val MAX_GAPS = 20

    private class Pool(val side: Int, var level: Double, var touches: Int, val born: Int, val day: Boolean)
    private class Gap(val dir: Int, val lo: Double, val hi: Double)

    fun compute(s: Series, atr: DoubleArray, trend: IntArray, k: Int = 2): Liquidity {
        val n = s.size
        val sweep = IntArray(n)
        val depth = DoubleArray(n)
        val level = DoubleArray(n) { Double.NaN }
        val touches = IntArray(n)
        val dayFlag = BooleanArray(n)
        val stopRun = IntArray(n)
        val inducement = IntArray(n)
        val buyPool = DoubleArray(n) { Double.NaN }
        val buyTouches = IntArray(n)
        val sellPool = DoubleArray(n) { Double.NaN }
        val sellTouches = IntArray(n)
        val voidAbove = DoubleArray(n) { Double.NaN }
        val voidBelow = DoubleArray(n) { Double.NaN }
        val out = Liquidity(sweep, depth, level, touches, dayFlag, stopRun, inducement, buyPool, buyTouches, sellPool, sellTouches, voidAbove, voidBelow)
        if (n == 0) return out

        val major = PivotFinder.find(s, k)
        val minor = PivotFinder.find(s, 1)
        var hi = 0
        var lo = 0
        var mhi = 0
        var mlo = 0
        var minorHigh = Double.NaN
        var minorLow = Double.NaN
        val pools = ArrayList<Pool>()
        val gaps = ArrayList<Gap>()
        var dayHigh = s.h[0]
        var dayLow = s.l[0]

        for (i in 0 until n) {
            val prevAtr = max(atr[if (i > 0) i - 1 else 0], 1e-12)
            if (i > 0 && s.t[i] / Ind.DAY_MS != s.t[i - 1] / Ind.DAY_MS) {
                pools += Pool(1, dayHigh, DAY_POOL_TOUCHES, i, true)
                pools += Pool(-1, dayLow, DAY_POOL_TOUCHES, i, true)
                dayHigh = s.h[i]
                dayLow = s.l[i]
            } else {
                dayHigh = max(dayHigh, s.h[i])
                dayLow = min(dayLow, s.l[i])
            }
            val tol = EQUAL_TOLERANCE_ATR * prevAtr
            while (hi < major.highs.size && major.highs[hi].confirmedAt <= i) { merge(pools, 1, major.highs[hi].price, tol, i); hi++ }
            while (lo < major.lows.size && major.lows[lo].confirmedAt <= i) { merge(pools, -1, major.lows[lo].price, tol, i); lo++ }
            while (mhi < minor.highs.size && minor.highs[mhi].confirmedAt <= i) { minorHigh = minor.highs[mhi].price; mhi++ }
            while (mlo < minor.lows.size && minor.lows[mlo].confirmedAt <= i) { minorLow = minor.lows[mlo].price; mlo++ }

            // sweeps and breaks
            var bestSide = 0
            var bestPool: Pool? = null
            val it = pools.iterator()
            while (it.hasNext()) {
                val p = it.next()
                if (i - p.born > POOL_MAX_AGE) { it.remove(); continue }
                if (p.side > 0 && s.h[i] > p.level && (s.h[i] - p.level) / prevAtr >= MIN_SWEEP_ATR) {
                    if (s.c[i] < p.level && better(p, bestPool)) { bestSide = -1; bestPool = p }
                    it.remove()
                } else if (p.side < 0 && s.l[i] < p.level && (p.level - s.l[i]) / prevAtr >= MIN_SWEEP_ATR) {
                    if (s.c[i] > p.level && better(p, bestPool)) { bestSide = 1; bestPool = p }
                    it.remove()
                }
            }
            val hit = bestPool
            if (hit != null) {
                sweep[i] = bestSide
                level[i] = hit.level
                touches[i] = hit.touches
                dayFlag[i] = hit.day
                depth[i] = (if (bestSide < 0) s.h[i] - hit.level else hit.level - s.l[i]) / prevAtr
                val range = s.h[i] - s.l[i]
                if (range > 0.0) {
                    val wick = if (bestSide < 0) s.h[i] - max(s.o[i], s.c[i]) else min(s.o[i], s.c[i]) - s.l[i]
                    if (wick / range >= 0.5) stopRun[i] = bestSide
                }
            }
            while (pools.size > MAX_POOLS) pools.removeAt(0)

            // nearest remaining pools around the close
            var bp = Double.NaN
            var bt = 0
            var sp = Double.NaN
            var st = 0
            for (p in pools) {
                if (p.side > 0 && p.level > s.c[i] && (bp.isNaN() || p.level < bp)) { bp = p.level; bt = p.touches }
                if (p.side < 0 && p.level < s.c[i] && (sp.isNaN() || p.level > sp)) { sp = p.level; st = p.touches }
            }
            buyPool[i] = bp
            buyTouches[i] = bt
            sellPool[i] = sp
            sellTouches[i] = st

            // inducement: a minor swing taken against the prevailing trend and reclaimed
            val t = if (i > 0) trend[i - 1] else 0
            if (t > 0 && !minorLow.isNaN() && s.l[i] < minorLow && s.c[i] > minorLow) { inducement[i] = 1; minorLow = Double.NaN }
            else if (t < 0 && !minorHigh.isNaN() && s.h[i] > minorHigh && s.c[i] < minorHigh) { inducement[i] = -1; minorHigh = Double.NaN }

            // voids: gaps stay until price trades fully through them
            val g = gaps.iterator()
            while (g.hasNext()) {
                val x = g.next()
                if ((x.dir > 0 && s.l[i] <= x.lo) || (x.dir < 0 && s.h[i] >= x.hi)) g.remove()
            }
            if (i >= 2) {
                val up = s.l[i] - s.h[i - 2]
                val down = s.l[i - 2] - s.h[i]
                if (up >= VOID_MIN_ATR * prevAtr) gaps += Gap(1, s.h[i - 2], s.l[i])
                else if (down >= VOID_MIN_ATR * prevAtr) gaps += Gap(-1, s.h[i], s.l[i - 2])
                while (gaps.size > MAX_GAPS) gaps.removeAt(0)
            }
            var va = Double.NaN
            var vb = Double.NaN
            for (x in gaps) {
                if (x.lo > s.c[i] && (va.isNaN() || x.lo < va)) va = x.lo
                if (x.hi < s.c[i] && (vb.isNaN() || x.hi > vb)) vb = x.hi
            }
            voidAbove[i] = va
            voidBelow[i] = vb
        }
        return out
    }

    private fun better(p: Pool, cur: Pool?): Boolean = cur == null || p.touches > cur.touches

    private fun merge(pools: ArrayList<Pool>, side: Int, price: Double, tol: Double, i: Int) {
        for (p in pools) {
            if (p.side == side && !p.day && Math.abs(p.level - price) <= tol) {
                p.level = if (side > 0) max(p.level, price) else min(p.level, price)
                p.touches++
                return
            }
        }
        pools += Pool(side, price, 1, i, false)
    }
}
