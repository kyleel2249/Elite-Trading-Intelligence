package com.scalper.bot.desk.intel

import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max

/** A confirmed swing point. A pivot at [index] only becomes known [confirmedAt] = index + k; engines never read it earlier. */
class Pivot(val index: Int, val price: Double, val confirmedAt: Int)

class Pivots(val highs: List<Pivot>, val lows: List<Pivot>)

object PivotFinder {
    /** Fractal pivots: strictly higher (lower) than k bars before, at least as high (low) as k bars after. */
    fun find(s: Series, k: Int): Pivots {
        val highs = ArrayList<Pivot>()
        val lows = ArrayList<Pivot>()
        for (p in k until s.size - k) {
            var isHigh = true
            var isLow = true
            for (j in 1..k) {
                if (!(s.h[p] > s.h[p - j] && s.h[p] >= s.h[p + j])) isHigh = false
                if (!(s.l[p] < s.l[p - j] && s.l[p] <= s.l[p + j])) isLow = false
            }
            if (isHigh) highs += Pivot(p, s.h[p], p + k)
            if (isLow) lows += Pivot(p, s.l[p], p + k)
        }
        return Pivots(highs, lows)
    }
}

/**
 * Institutional market structure, one value per bar and each computed from bars up to that bar only.
 * trend: +1 / -1 after the latest confirmed break. event: 1 BOS up, 2 CHoCH/MSS up, -1 BOS down, -2 CHoCH/MSS down.
 * displacement: +1 / -1 on an impulsive candle. ob/fvg retest: +1 / -1 on the bar price first returns to an unmitigated zone.
 */
class Structure(
    val trend: IntArray,
    val event: IntArray,
    val displacement: IntArray,
    val swingHigh: DoubleArray,
    val swingLow: DoubleArray,
    val obRetest: IntArray,
    val obLo: DoubleArray,
    val obHi: DoubleArray,
    val obAge: IntArray,
    val fvgFormed: IntArray,
    val fvgRetest: IntArray,
    val fvgLo: DoubleArray,
    val fvgHi: DoubleArray,
    val fvgAge: IntArray
)

object StructureEngine {
    const val DISPLACEMENT_ATR = 1.5
    const val DISPLACEMENT_CLOSE = 0.7
    const val FVG_MIN_ATR = 0.1
    private const val OB_LOOKBACK = 10
    private const val ZONE_MAX_AGE = 300
    private const val MAX_ZONES = 24

    private class Zone(val dir: Int, val lo: Double, val hi: Double, val born: Int)

    fun compute(s: Series, atr: DoubleArray, k: Int): Structure {
        val n = s.size
        val trend = IntArray(n)
        val event = IntArray(n)
        val disp = IntArray(n)
        val swingHigh = DoubleArray(n) { Double.NaN }
        val swingLow = DoubleArray(n) { Double.NaN }
        val obRetest = IntArray(n)
        val obLo = DoubleArray(n) { Double.NaN }
        val obHi = DoubleArray(n) { Double.NaN }
        val obAge = IntArray(n)
        val fvgFormed = IntArray(n)
        val fvgRetest = IntArray(n)
        val fvgLo = DoubleArray(n) { Double.NaN }
        val fvgHi = DoubleArray(n) { Double.NaN }
        val fvgAge = IntArray(n)
        if (n == 0) return Structure(trend, event, disp, swingHigh, swingLow, obRetest, obLo, obHi, obAge, fvgFormed, fvgRetest, fvgLo, fvgHi, fvgAge)

        val piv = PivotFinder.find(s, k)
        var hi = 0
        var lo = 0
        var curH = Double.NaN
        var curL = Double.NaN
        var hBroken = true
        var lBroken = true
        var tr = 0
        val obs = ArrayList<Zone>()
        val fvgs = ArrayList<Zone>()

        for (i in 0 until n) {
            while (hi < piv.highs.size && piv.highs[hi].confirmedAt <= i) { curH = piv.highs[hi].price; hBroken = false; hi++ }
            while (lo < piv.lows.size && piv.lows[lo].confirmedAt <= i) { curL = piv.lows[lo].price; lBroken = false; lo++ }
            val prevAtr = max(atr[if (i > 0) i - 1 else 0], 1e-12)

            var ev = 0
            if (!hBroken && s.c[i] > curH) {
                ev = if (tr >= 0) 1 else 2
                tr = 1
                hBroken = true
            } else if (!lBroken && s.c[i] < curL) {
                ev = if (tr <= 0) -1 else -2
                tr = -1
                lBroken = true
            }
            event[i] = ev
            trend[i] = tr
            swingHigh[i] = curH
            swingLow[i] = curL

            val body = abs(s.c[i] - s.o[i])
            val range = s.h[i] - s.l[i]
            if (range > 0.0 && body >= DISPLACEMENT_ATR * prevAtr) {
                val loc = (s.c[i] - s.l[i]) / range
                if (s.c[i] > s.o[i] && loc >= DISPLACEMENT_CLOSE) disp[i] = 1
                else if (s.c[i] < s.o[i] && loc <= 1.0 - DISPLACEMENT_CLOSE) disp[i] = -1
            }

            // Zones created on earlier bars are tested first, so a zone is never retested on the bar that created it.
            touch(obs, s, i, obRetest, obLo, obHi, obAge)
            touch(fvgs, s, i, fvgRetest, fvgLo, fvgHi, fvgAge)

            if (ev != 0) {
                val up = ev > 0
                val want = if (up) 1 else -1
                var impulsive = false
                for (j in max(0, i - 2)..i) if (disp[j] == want) impulsive = true
                if (impulsive) {
                    var j = i - 1
                    val stop = max(0, i - OB_LOOKBACK)
                    while (j >= stop) {
                        val opposite = if (up) s.c[j] < s.o[j] else s.c[j] > s.o[j]
                        if (opposite) {
                            obs += Zone(want, s.l[j], s.h[j], i)
                            break
                        }
                        j--
                    }
                    while (obs.size > MAX_ZONES) obs.removeAt(0)
                }
            }
            if (i >= 2) {
                val gapUp = s.l[i] - s.h[i - 2]
                val gapDown = s.l[i - 2] - s.h[i]
                if (gapUp > 0.0 && gapUp >= FVG_MIN_ATR * prevAtr) {
                    fvgs += Zone(1, s.h[i - 2], s.l[i], i)
                    fvgFormed[i] = 1
                } else if (gapDown > 0.0 && gapDown >= FVG_MIN_ATR * prevAtr) {
                    fvgs += Zone(-1, s.h[i], s.l[i - 2], i)
                    fvgFormed[i] = -1
                }
                while (fvgs.size > MAX_ZONES) fvgs.removeAt(0)
            }
        }
        return Structure(trend, event, disp, swingHigh, swingLow, obRetest, obLo, obHi, obAge, fvgFormed, fvgRetest, fvgLo, fvgHi, fvgAge)
    }

    /** First touch mitigates a zone (it is reported once and dropped); a close through the far side invalidates it. */
    private fun touch(
        zones: ArrayList<Zone>, s: Series, i: Int,
        outDir: IntArray, outLo: DoubleArray, outHi: DoubleArray, outAge: IntArray
    ) {
        val it = zones.iterator()
        while (it.hasNext()) {
            val z = it.next()
            if (i - z.born > ZONE_MAX_AGE) { it.remove(); continue }
            if (z.dir > 0) {
                if (s.c[i] < z.lo) { it.remove(); continue }
                if (s.l[i] <= z.hi) {
                    if (outDir[i] == 0) { outDir[i] = 1; outLo[i] = z.lo; outHi[i] = z.hi; outAge[i] = i - z.born }
                    it.remove()
                }
            } else {
                if (s.c[i] > z.hi) { it.remove(); continue }
                if (s.h[i] >= z.lo) {
                    if (outDir[i] == 0) { outDir[i] = -1; outLo[i] = z.lo; outHi[i] = z.hi; outAge[i] = i - z.born }
                    it.remove()
                }
            }
        }
    }
}
