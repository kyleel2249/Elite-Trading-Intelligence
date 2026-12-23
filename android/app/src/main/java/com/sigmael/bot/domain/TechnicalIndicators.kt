package com.sigmael.bot.domain

/**
 * Deterministic indicator implementations for native chart presentation and
 * parity testing. These values are analytical only and never authorize orders.
 */
object TechnicalIndicators {
    fun sma(values: List<Double>, period: Int): List<Double?> {
        require(period > 0) { "period must be positive" }
        val result = MutableList<Double?>(values.size) { null }
        if (values.size < period) return result
        var sum = 0.0
        values.forEachIndexed { index, value ->
            require(value.isFinite()) { "indicator input must be finite" }
            sum += value
            if (index >= period) sum -= values[index - period]
            if (index >= period - 1) result[index] = sum / period
        }
        return result
    }

    fun ema(values: List<Double>, period: Int): List<Double?> {
        require(period > 0) { "period must be positive" }
        val result = MutableList<Double?>(values.size) { null }
        if (values.size < period) return result
        values.forEach { require(it.isFinite()) { "indicator input must be finite" } }
        val alpha = 2.0 / (period + 1.0)
        var current = values.take(period).average()
        result[period - 1] = current
        for (index in period until values.size) {
            current = alpha * values[index] + (1.0 - alpha) * current
            result[index] = current
        }
        return result
    }

    /** Wilder RSI. A flat sequence returns 50; a one-way rise returns 100. */
    fun rsi(closes: List<Double>, period: Int = 14): List<Double?> {
        require(period > 0) { "period must be positive" }
        val result = MutableList<Double?>(closes.size) { null }
        if (closes.size <= period) return result
        closes.forEach { require(it.isFinite()) { "indicator input must be finite" } }
        var gains = 0.0
        var losses = 0.0
        for (index in 1..period) {
            val change = closes[index] - closes[index - 1]
            if (change >= 0.0) gains += change else losses -= change
        }
        var averageGain = gains / period
        var averageLoss = losses / period
        fun value(): Double = when {
            averageGain == 0.0 && averageLoss == 0.0 -> 50.0
            averageLoss == 0.0 -> 100.0
            averageGain == 0.0 -> 0.0
            else -> 100.0 - 100.0 / (1.0 + averageGain / averageLoss)
        }
        result[period] = value()
        for (index in period + 1 until closes.size) {
            val change = closes[index] - closes[index - 1]
            val gain = maxOf(change, 0.0)
            val loss = maxOf(-change, 0.0)
            averageGain = ((averageGain * (period - 1)) + gain) / period
            averageLoss = ((averageLoss * (period - 1)) + loss) / period
            result[index] = value()
        }
        return result
    }

    /** Wilder ATR from validated OHLC bars. */
    fun atr(bars: List<MarketBar>, period: Int = 14): List<Double?> {
        require(period > 0) { "period must be positive" }
        val result = MutableList<Double?>(bars.size) { null }
        if (bars.size < period) return result
        require(bars.all { it.isValid() }) { "ATR requires valid OHLC bars" }
        val trueRanges = bars.mapIndexed { index, bar ->
            if (index == 0) bar.high - bar.low
            else {
                val previousClose = bars[index - 1].close
                maxOf(bar.high - bar.low, kotlin.math.abs(bar.high - previousClose), kotlin.math.abs(bar.low - previousClose))
            }
        }
        var current = trueRanges.take(period).average()
        result[period - 1] = current
        for (index in period until bars.size) {
            current = ((current * (period - 1)) + trueRanges[index]) / period
            result[index] = current
        }
        return result
    }
}
