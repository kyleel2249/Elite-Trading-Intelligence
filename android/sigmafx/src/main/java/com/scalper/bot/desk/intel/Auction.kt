package com.scalper.bot.desk.intel

import com.scalper.bot.desk.Ind
import com.scalper.bot.strategy.Series
import java.util.TreeMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Auction-market intelligence, one value per bar, causal. The profile restarts every UTC day and is "developing": it only holds
 * volume traded so far. Candle volume is spread evenly across each candle's range (an approximation; no tick data).
 * valueRel: close vs the previous day's value area (+1 above, -1 below). acceptance: 4+ consecutive closes outside it;
 * acceptStart marks the first such bar. rejection: +1 probe below previous VAL closed back inside, -1 mirror at VAH.
 * migration: developing POC minus previous POC, in ATRs.
 */
class Auction(
    val vwap: DoubleArray,
    val vwapZ: DoubleArray,
    val poc: DoubleArray,
    val valueHigh: DoubleArray,
    val valueLow: DoubleArray,
    val hvn: DoubleArray,
    val lvn: DoubleArray,
    val pdPoc: DoubleArray,
    val pdValueHigh: DoubleArray,
    val pdValueLow: DoubleArray,
    val pdHigh: DoubleArray,
    val pdLow: DoubleArray,
    val valueRel: IntArray,
    val acceptance: IntArray,
    val acceptStart: IntArray,
    val rejection: IntArray,
    val migration: DoubleArray,
    /** POC of the last [AuctionEngine.LOCAL_WINDOW] candles, computed per bar on first request. */
    val localPoc: LazyValues<Double>,
    val dayBars: IntArray
)

object AuctionEngine {
    const val MIN_PROFILE_BARS = 6
    const val ACCEPT_BARS = 4
    const val LOCAL_WINDOW = 48
    private const val VALUE_SHARE = 0.7
    private const val MAX_KEYS_PER_BAR = 400

    private class Profile(val bucket: Double) {
        val vol = TreeMap<Int, Double>()
        var total = 0.0

        fun add(l: Double, h: Double, v: Double) {
            var a = floor(l / bucket).toInt()
            val b = floor(h / bucket).toInt()
            if (b - a > MAX_KEYS_PER_BAR) a = b - MAX_KEYS_PER_BAR
            val share = v / (b - a + 1)
            for (key in a..b) vol[key] = (vol[key] ?: 0.0) + share
            total += v
        }

        fun price(key: Int) = (key + 0.5) * bucket
    }

    private class Stats(val poc: Double, val vah: Double, val val_: Double, val hvn: Double, val lvn: Double)

    private fun stats(p: Profile, close: Double): Stats? {
        if (p.vol.isEmpty() || p.total <= 0.0) return null
        val keys = p.vol.keys.toIntArray()
        val vs = DoubleArray(keys.size) { p.vol[keys[it]] ?: 0.0 }
        var pi = 0
        for (j in vs.indices) if (vs[j] > vs[pi]) pi = j
        var lo = pi
        var hi = pi
        var acc = vs[pi]
        while (acc < VALUE_SHARE * p.total && (lo > 0 || hi < vs.size - 1)) {
            val down = if (lo > 0) vs[lo - 1] else -1.0
            val up = if (hi < vs.size - 1) vs[hi + 1] else -1.0
            if (up >= down) { hi++; acc += vs[hi] } else { lo--; acc += vs[lo] }
        }
        val mean = p.total / vs.size
        var hvn = Double.NaN
        var lvn = Double.NaN
        for (j in vs.indices) {
            val left = if (j > 0) vs[j - 1] else -1.0
            val right = if (j < vs.size - 1) vs[j + 1] else -1.0
            val px = p.price(keys[j])
            if (vs[j] >= 1.5 * mean && vs[j] >= left && vs[j] >= right && (hvn.isNaN() || Math.abs(px - close) < Math.abs(hvn - close))) hvn = px
            if (j in 1 until vs.size - 1 && vs[j] <= 0.5 * mean && vs[j] <= left && vs[j] <= right && (lvn.isNaN() || Math.abs(px - close) < Math.abs(lvn - close))) lvn = px
        }
        return Stats(p.price(keys[pi]), (keys[hi] + 1) * p.bucket, keys[lo] * p.bucket, hvn, lvn)
    }

    private fun localPoc(s: Series, atr: DoubleArray): LazyValues<Double> {
        val h = s.h; val l = s.l; val v = s.v; val c = s.c
        return LazyValues(s.size) { i ->
            if (i < LOCAL_WINDOW) Double.NaN else {
                val bucket = max(0.25 * max(atr[i - 1], 1e-12), 1e-6 * c[i])
                val local = Profile(bucket)
                for (j in i - LOCAL_WINDOW + 1..i) local.add(l[j], h[j], v[j])
                var best = Int.MIN_VALUE
                var bestV = -1.0
                for ((key, vol) in local.vol) if (vol > bestV) { bestV = vol; best = key }
                if (best != Int.MIN_VALUE) local.price(best) else Double.NaN
            }
        }
    }

    fun compute(s: Series, atr: DoubleArray): Auction {
        val n = s.size
        fun nan() = DoubleArray(n) { Double.NaN }
        val vwap = DoubleArray(n)
        val vwapZ = DoubleArray(n)
        val poc = nan(); val vah = nan(); val val_ = nan(); val hvn = nan(); val lvn = nan()
        val pdPoc = nan(); val pdVah = nan(); val pdVal = nan(); val pdHigh = nan(); val pdLow = nan()
        val rel = IntArray(n); val accept = IntArray(n); val acceptStart = IntArray(n); val rej = IntArray(n)
        val migration = DoubleArray(n)
        val dayBars = IntArray(n)

        var profile: Profile? = null
        var last: Stats? = null
        var dayHigh = 0.0
        var dayLow = 0.0
        var pv = 0.0
        var pv2 = 0.0
        var vv = 0.0
        var bars = 0
        var run = 0
        var cPoc = Double.NaN; var cVah = Double.NaN; var cVal = Double.NaN; var cHigh = Double.NaN; var cLow = Double.NaN

        for (i in 0 until n) {
            val prevAtr = max(atr[if (i > 0) i - 1 else 0], 1e-12)
            if (i == 0 || s.t[i] / Ind.DAY_MS != s.t[i - 1] / Ind.DAY_MS) {
                val finished = last
                if (i > 0 && finished != null) {
                    cPoc = finished.poc; cVah = finished.vah; cVal = finished.val_; cHigh = dayHigh; cLow = dayLow
                }
                profile = Profile(max(0.25 * prevAtr, 1e-6 * s.c[i]))
                last = null
                dayHigh = s.h[i]; dayLow = s.l[i]
                pv = 0.0; pv2 = 0.0; vv = 0.0; bars = 0
            }
            val pr = profile!!
            pr.add(s.l[i], s.h[i], s.v[i])
            bars++
            dayBars[i] = bars
            dayHigh = max(dayHigh, s.h[i]); dayLow = minOf(dayLow, s.l[i])
            val tp = (s.h[i] + s.l[i] + s.c[i]) / 3.0
            pv += tp * s.v[i]; pv2 += tp * tp * s.v[i]; vv += s.v[i]
            vwap[i] = if (vv > 0.0) pv / vv else tp
            val sd = if (vv > 0.0) sqrt(max(pv2 / vv - vwap[i] * vwap[i], 0.0)) else 0.0
            vwapZ[i] = if (bars >= MIN_PROFILE_BARS && sd > 1e-12) (s.c[i] - vwap[i]) / sd else 0.0

            if (bars >= MIN_PROFILE_BARS) {
                val st = stats(pr, s.c[i])
                last = st
                if (st != null) { poc[i] = st.poc; vah[i] = st.vah; val_[i] = st.val_; hvn[i] = st.hvn; lvn[i] = st.lvn }
            }
            pdPoc[i] = cPoc; pdVah[i] = cVah; pdVal[i] = cVal; pdHigh[i] = cHigh; pdLow[i] = cLow

            if (!cVah.isNaN()) {
                rel[i] = if (s.c[i] > cVah) 1 else if (s.c[i] < cVal) -1 else 0
                run = when {
                    rel[i] > 0 -> if (run > 0) run + 1 else 1
                    rel[i] < 0 -> if (run < 0) run - 1 else -1
                    else -> 0
                }
                if (Math.abs(run) >= ACCEPT_BARS) accept[i] = if (run > 0) 1 else -1
                if (Math.abs(run) == ACCEPT_BARS) acceptStart[i] = if (run > 0) 1 else -1
                if (s.l[i] < cVal && s.c[i] >= cVal && s.c[i] <= cVah) rej[i] = 1
                else if (s.h[i] > cVah && s.c[i] <= cVah && s.c[i] >= cVal) rej[i] = -1
                if (!poc[i].isNaN() && !cPoc.isNaN()) migration[i] = (poc[i] - cPoc) / prevAtr
            }
        }
        return Auction(vwap, vwapZ, poc, vah, val_, hvn, lvn, pdPoc, pdVah, pdVal, pdHigh, pdLow, rel, accept, acceptStart, rej, migration, localPoc(s, atr), dayBars)
    }
}
