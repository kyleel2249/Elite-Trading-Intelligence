package com.scalper.bot.trading

import com.scalper.bot.desk.intel.LiquidityEngine
import com.scalper.bot.desk.intel.PivotFinder
import com.scalper.bot.desk.intel.StructureEngine
import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max
import org.json.JSONObject

/**
 * Read-only ICT + Fibonacci confluence evidence for Forex signals.
 *
 * This module is deliberately advisory: it enriches the order audit and agent brief but does not
 * bypass or replace the existing strategy, session, freshness, governance, risk or exchange gates.
 * All pivots are used only after their right-hand confirmation bars have closed.
 */
data class IctFibEvidence(
    val direction: Int,
    val score: Int,
    val oteLow: Double?,
    val oteHigh: Double?,
    val fib382: Double?,
    val fib500: Double?,
    val fib618: Double?,
    val fib705: Double?,
    val fib786: Double?,
    val extension1272: Double?,
    val extension1618: Double?,
    val liquiditySweep: Boolean,
    val marketStructureShift: Boolean,
    val displacement: Boolean,
    val fvgRetest: Boolean,
    val orderBlockRetest: Boolean,
    val inOte: Boolean,
    val note: String
) {
    val scoreBand: String get() = when {
        score >= 80 -> "high_confluence"
        score >= 65 -> "moderate_confluence"
        else -> "low_confluence"
    }
}

fun IctFibEvidence.toJson(): JSONObject = JSONObject().apply {
    put("version", "1.0")
    put("direction", if (direction > 0) "LONG" else "SHORT")
    put("score", score)
    put("scoreBand", scoreBand)
    put("note", note)
    put("oteLow", oteLow ?: JSONObject.NULL)
    put("oteHigh", oteHigh ?: JSONObject.NULL)
    put("fib382", fib382 ?: JSONObject.NULL)
    put("fib500", fib500 ?: JSONObject.NULL)
    put("fib618", fib618 ?: JSONObject.NULL)
    put("fib705", fib705 ?: JSONObject.NULL)
    put("fib786", fib786 ?: JSONObject.NULL)
    put("extension1272", extension1272 ?: JSONObject.NULL)
    put("extension1618", extension1618 ?: JSONObject.NULL)
    put("liquiditySweep", liquiditySweep)
    put("marketStructureShift", marketStructureShift)
    put("displacement", displacement)
    put("fvgRetest", fvgRetest)
    put("orderBlockRetest", orderBlockRetest)
    put("inOte", inOte)
    put("executionAuthority", "ADVISORY_ONLY")
}

object IctFibonacciConfluence {
    private const val ATR_PERIOD = 14
    private const val PIVOT_CONFIRMATION = 3

    fun evaluate(series: Series, direction: Int): IctFibEvidence {
        require(direction == 1 || direction == -1) { "direction must be +1 or -1" }
        if (series.size < ATR_PERIOD + PIVOT_CONFIRMATION * 2 + 5) {
            return empty(direction, "insufficient_closed_candles")
        }
        val atr = atrSeries(series)
        if (atr.lastOrNull()?.let { it > 0.0 && it.isFinite() } != true) {
            return empty(direction, "atr_unavailable")
        }

        val structure = StructureEngine.compute(series, atr, PIVOT_CONFIRMATION)
        val liquidity = LiquidityEngine.compute(series, atr, structure.trend, PIVOT_CONFIRMATION)
        val last = series.size - 1
        val pivots = PivotFinder.find(series, PIVOT_CONFIRMATION)
        val highs = pivots.highs.filter { it.confirmedAt <= last }
        val lows = pivots.lows.filter { it.confirmedAt <= last }

        val range = if (direction > 0) {
            val high = highs.lastOrNull()
            val low = high?.let { h -> lows.lastOrNull { it.index < h.index } }
            if (high == null || low == null || high.price <= low.price) null else low.price to high.price
        } else {
            val low = lows.lastOrNull()
            val high = low?.let { l -> highs.lastOrNull { it.index < l.index } }
            if (high == null || low == null || high.price <= low.price) null else low.price to high.price
        }

        val lo = range?.first
        val hi = range?.second
        val width = if (lo != null && hi != null) hi - lo else 0.0
        val retrace = if (width > 0.0) {
            fun level(ratio: Double) = if (direction > 0) hi!! - width * ratio else lo!! + width * ratio
            listOf(level(0.382), level(0.5), level(0.618), level(0.705), level(0.786))
        } else emptyList()
        val oteA = retrace.getOrNull(2)
        val oteB = retrace.getOrNull(4)
        val price = series.c[last]
        val inOte = oteA != null && oteB != null && price >= minOf(oteA, oteB) && price <= maxOf(oteA, oteB)

        val sweep = liquidity.sweep[last] == direction
        val event = structure.event[last]
        val mss = if (direction > 0) event == 2 else event == -2
        val displacement = structure.displacement[last] == direction
        val fvg = structure.fvgRetest[last] == direction
        val ob = structure.obRetest[last] == direction
        val trendAligned = structure.trend[last] == direction

        // Weighted evidence score; a score is descriptive, never a standalone order authorization.
        var score = 0
        if (trendAligned) score += 15
        if (sweep) score += 20
        if (mss) score += 15
        if (displacement) score += 10
        if (fvg) score += 15
        if (ob) score += 10
        if (inOte) score += 15

        val ext1272 = if (width > 0.0) {
            if (direction > 0) lo!! + width * 1.272 else hi!! - width * 1.272
        } else null
        val ext1618 = if (width > 0.0) {
            if (direction > 0) lo!! + width * 1.618 else hi!! - width * 1.618
        } else null
        val note = buildList {
            if (range == null) add("no_confirmed_fibonacci_dealing_range")
            if (sweep) add("liquidity_sweep")
            if (mss) add("market_structure_shift")
            if (displacement) add("displacement")
            if (fvg) add("fvg_retest")
            if (ob) add("order_block_retest")
            if (inOte) add("ote_alignment")
            if (isEmpty()) add("limited_ict_fibonacci_confluence")
        }.joinToString(",")

        return IctFibEvidence(
            direction, score, oteA?.let { minOf(it, oteB!!) }, oteB?.let { maxOf(oteA!!, it) },
            retrace.getOrNull(0), retrace.getOrNull(1), retrace.getOrNull(2),
            retrace.getOrNull(3), retrace.getOrNull(4), ext1272, ext1618,
            sweep, mss, displacement, fvg, ob, inOte, note
        )
    }

    private fun atrSeries(s: Series): DoubleArray {
        val out = DoubleArray(s.size) { Double.NaN }
        for (i in 1 until s.size) {
            val start = max(1, i - ATR_PERIOD + 1)
            var sum = 0.0
            var count = 0
            for (j in start..i) {
                sum += max(s.h[j] - s.l[j], max(abs(s.h[j] - s.c[j - 1]), abs(s.l[j] - s.c[j - 1])))
                count++
            }
            if (count > 0) out[i] = sum / count
        }
        if (s.size > 1) out[0] = out[1]
        return out
    }

    private fun empty(direction: Int, note: String) = IctFibEvidence(
        direction, 0, null, null, null, null, null, null, null, null, null,
        false, false, false, false, false, false, note
    )
}
