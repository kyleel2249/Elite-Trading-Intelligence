package com.scalper.bot.desk.intel

import com.scalper.bot.desk.Ind
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.TradingSession
import java.util.WeakHashMap

/**
 * Values computed on first request and remembered, indexed like an array. Used for the two costly per-bar series that most agents
 * never read. A producer must capture arrays, never the [Series] itself: the cache is weakly keyed by that Series.
 */
class LazyValues<T>(val size: Int, private val compute: (Int) -> T) {
    private val done = BooleanArray(size)
    private val values = arrayOfNulls<Any?>(size)

    @Suppress("UNCHECKED_CAST")
    operator fun get(i: Int): T = synchronized(this) {
        if (!done[i]) { values[i] = compute(i); done[i] = true }
        values[i] as T
    }
}

/** Aggregates candles into a higher timeframe and exposes only bars that are complete at each lower-timeframe bar. */
object Resampler {
    class Result(val htf: Series, val completed: IntArray)

    /** Candle spacing, from the first 50 gaps (a fixed prefix, so a longer series never changes it). */
    fun barMs(s: Series): Long {
        val gaps = ArrayList<Long>()
        for (i in 1 until minOf(s.size, 51)) if (s.t[i] > s.t[i - 1]) gaps += s.t[i] - s.t[i - 1]
        if (gaps.isEmpty()) return 60_000L
        gaps.sort()
        return gaps[gaps.size / 2]
    }

    /** completed[i] = index of the last higher-timeframe bar finished by the close of bar i (-1 when none). */
    fun resample(s: Series, factor: Int): Result {
        val n = s.size
        val bar = barMs(s)
        val period = bar * factor
        val t = ArrayList<Long>(); val o = ArrayList<Double>(); val h = ArrayList<Double>()
        val l = ArrayList<Double>(); val c = ArrayList<Double>(); val v = ArrayList<Double>()
        val completed = IntArray(n)
        var bucket = Long.MIN_VALUE
        for (i in 0 until n) {
            val b = Math.floorDiv(s.t[i], period)
            if (b != bucket) {
                bucket = b
                t += b * period; o += s.o[i]; h += s.h[i]; l += s.l[i]; c += s.c[i]; v += s.v[i]
            } else {
                val g = t.size - 1
                h[g] = maxOf(h[g], s.h[i]); l[g] = minOf(l[g], s.l[i]); c[g] = s.c[i]; v[g] = v[g] + s.v[i]
            }
            val idx = t.size - 1
            completed[i] = if ((s.t[i] + bar) % period == 0L) idx else idx - 1
        }
        val htf = Series(t.toLongArray(), o.toDoubleArray(), h.toDoubleArray(), l.toDoubleArray(), c.toDoubleArray(), v.toDoubleArray())
        return Result(htf, completed)
    }
}

/**
 * Higher-timeframe context mapped onto lower-timeframe bars (only completed higher bars are read).
 * trend/lastEvent from HTF structure; buyTarget/sellTarget are HTF liquidity pools; voids are unfilled HTF gaps.
 */
class Htf(
    val factor: Int,
    val ready: Boolean,
    val trend: IntArray,
    val lastEvent: IntArray,
    val buyTarget: DoubleArray,
    val sellTarget: DoubleArray,
    val voidAbove: DoubleArray,
    val voidBelow: DoubleArray
)

object MultiTimeframeEngine {
    const val MIN_HTF_BARS = 20

    fun compute(s: Series, factor: Int): Htf {
        val n = s.size
        val trend = IntArray(n); val last = IntArray(n)
        val buy = DoubleArray(n) { Double.NaN }; val sell = DoubleArray(n) { Double.NaN }
        val va = DoubleArray(n) { Double.NaN }; val vb = DoubleArray(n) { Double.NaN }
        val r = Resampler.resample(s, factor)
        if (r.htf.size < MIN_HTF_BARS) return Htf(factor, false, trend, last, buy, sell, va, vb)
        val atr = Ind.atr(r.htf, 14)
        val st = StructureEngine.compute(r.htf, atr, 3)
        val lq = LiquidityEngine.compute(r.htf, atr, st.trend, 2)
        val running = IntArray(r.htf.size)
        var e = 0
        for (j in running.indices) { if (st.event[j] != 0) e = st.event[j]; running[j] = e }
        for (i in 0 until n) {
            val j = r.completed[i]
            if (j < 0) continue
            trend[i] = st.trend[j]; last[i] = running[j]
            buy[i] = lq.buyPool[j]; sell[i] = lq.sellPool[j]
            va[i] = lq.voidAbove[j]; vb[i] = lq.voidBelow[j]
        }
        return Htf(factor, true, trend, last, buy, sell, va, vb)
    }
}

/** Volatility state per bar: 0 compression, 1 normal, 2 expansion (short ATR against long ATR). */
object VolState {
    const val COMPRESSION = 0
    const val NORMAL = 1
    const val EXPANSION = 2

    fun compute(s: Series): IntArray {
        val short = Ind.atr(s, 7)
        val long = Ind.atr(s, 50)
        return IntArray(s.size) { i ->
            if (i < 50 || long[i] <= 0.0) NORMAL
            else { val r = short[i] / long[i]; if (r < 0.7) COMPRESSION else if (r > 1.3) EXPANSION else NORMAL }
        }
    }
}

/** Everything the institutional agents read, computed once per series. */
class Intel(
    val atr: DoubleArray,
    val micro: Structure,
    val major: Structure,
    val liquidity: Liquidity,
    val flow: OrderFlow,
    val auction: Auction,
    val regime: LazyValues<MarketRegime>,
    val volState: IntArray,
    /** Bit mask of open sessions: 1 Asia, 2 London, 4 New York. */
    val session: IntArray,
    val h1: Htf,
    val h4: Htf
)

object InstitutionalIntel {
    const val H1_FACTOR = 12
    const val H4_FACTOR = 48

    fun compute(s: Series, flow: BarFlow? = null): Intel {
        val atr = Ind.atr(s, 14)
        val micro = StructureEngine.compute(s, atr, 2)
        val major = StructureEngine.compute(s, atr, 5)
        val liquidity = LiquidityEngine.compute(s, atr, micro.trend, 2)
        val view = Series(s.t, s.o, s.h, s.l, s.c, s.v) // shares the arrays; keeps the cache key out of the lazy producer
        val regime = LazyValues(s.size) { i -> RegimeDetector.detect(view, i + 1).regime }
        val session = IntArray(s.size) { i ->
            var m = 0
            if (SessionSchedule.isOpen(TradingSession.ASIA, s.t[i])) m = m or 1
            if (SessionSchedule.isOpen(TradingSession.LONDON, s.t[i])) m = m or 2
            if (SessionSchedule.isOpen(TradingSession.NEW_YORK, s.t[i])) m = m or 4
            m
        }
        return Intel(
            atr, micro, major, liquidity, OrderFlowEngine.compute(s, atr, flow), AuctionEngine.compute(s, atr),
            regime, VolState.compute(s), session,
            MultiTimeframeEngine.compute(s, H1_FACTOR), MultiTimeframeEngine.compute(s, H4_FACTOR)
        )
    }
}

/** Series are immutable, so one computation serves every agent and every lab candidate. Weakly keyed: no leak. */
object IntelCache {
    private val cache = WeakHashMap<Series, Intel>()

    fun of(s: Series): Intel = synchronized(cache) {
        cache[s] ?: InstitutionalIntel.compute(s).also { cache[s] = it }
    }
}
