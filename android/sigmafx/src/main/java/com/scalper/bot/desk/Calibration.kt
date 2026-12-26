package com.scalper.bot.desk

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import org.json.JSONObject

/**
 * Sizes the lab's stops and targets to the market being tested. The fixed percentages in [AgentStyle.range] suit a far more
 * volatile market than forex, where they were rarely reached, so the lab samples multiples of the typical candle range (ATR)
 * instead. The pass marks are not changed.
 */
object DeskCalibration {
    /** Median ATR(14) as a percent of price over the first [end] candles, or 0 when it cannot be measured. */
    fun atrPct(s: Series, end: Int = s.size): Double {
        val n = minOf(end, s.size)
        if (n < 30) return 0.0
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        val values = (15 until n).map { atr[it] / s.c[it] * 100.0 }.filter { it.isFinite() && it > 0.0 }.sorted()
        return if (values.isEmpty()) 0.0 else values[values.size / 2]
    }

    /**
     * [style]'s search space with stops and targets in multiples of [atrPct]. A target is never below twice the round-trip
     * cost and a stop never inside it. Returns the style's own range when volatility is unknown.
     */
    fun range(style: AgentStyle, atrPct: Double, roundTripPct: Double): ParamRange {
        val base = style.range
        if (!(atrPct > 0.0) || !atrPct.isFinite()) return base
        val day = style.department == Department.DAY_TRADING
        fun span(low: Double, high: Double, floor: Double): ClosedFloatingPointRange<Double> {
            val from = maxOf(low * atrPct, floor)
            return from..maxOf(high * atrPct, from * 1.5)
        }
        val sl = if (day) span(6.0, 16.0, roundTripPct) else span(4.0, 10.0, roundTripPct)
        val tp = if (day) span(10.0, 30.0, 2 * roundTripPct) else span(6.0, 16.0, 2 * roundTripPct)
        return ParamRange(base.fast, base.slow, base.thr, sl, tp, base.maxBars)
    }

    /** Taker fee in percent per side for each contract in a Bitget v2 contracts response. Implausible values are dropped. */
    fun parseTakerFees(body: String): Map<String, Double> = try {
        val data = JSONObject(body).getJSONArray("data")
        (0 until data.length()).mapNotNull { i ->
            val row = data.optJSONObject(i) ?: return@mapNotNull null
            val fee = row.optString("takerFeeRate").toDoubleOrNull()?.times(100.0) ?: return@mapNotNull null
            if (fee > 0.0 && fee <= 0.2) row.optString("symbol") to fee else null
        }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }
}
