package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic, explainable candle intelligence. This module produces a scored setup, never an order.
 * The execution/risk layers remain authoritative and must independently approve every live order.
 */
data class MarketCandle(
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
) {
    fun isValid(): Boolean = openTime >= 0 && listOf(open, high, low, close, volume).all { it.isFinite() } &&
        open > 0 && high >= max(open, close) && low <= min(open, close) && low > 0 && volume >= 0
}

enum class MarketRegime { TRENDING_UP, TRENDING_DOWN, RANGING, HIGH_VOLATILITY, INSUFFICIENT_DATA }
enum class SetupDirection { LONG, SHORT, NEUTRAL }

data class FairValueGap(val direction: SetupDirection, val lower: Double, val upper: Double, val candleIndex: Int)
data class IntelligenceResult(
    val regime: MarketRegime,
    val direction: SetupDirection,
    val score: Int,
    val reasons: List<String>,
    val bullishFvg: FairValueGap?,
    val bearishFvg: FairValueGap?,
    val bullishSweep: Boolean,
    val bearishSweep: Boolean,
    val bullishBreakOfStructure: Boolean,
    val bearishBreakOfStructure: Boolean,
    val atrPercent: Double,
    val volumeRatio: Double
)

object InstitutionalCandleIntelligence {
    fun analyze(candles: List<MarketCandle>): IntelligenceResult {
        val data = candles.takeLast(250)
        if (data.size < 30 || data.any { !it.isValid() }) return emptyResult()

        val ranges = data.map { it.high - it.low }
        val trueRanges = data.zipWithNext().map { (previous, current) ->
            max(current.high - current.low, max(abs(current.high - previous.close), abs(current.low - previous.close)))
        }
        val atr = trueRanges.takeLast(14).average()
        val last = data.last()
        val atrPct = if (last.close > 0) atr / last.close * 100.0 else 0.0
        val meanRange = ranges.dropLast(1).takeLast(50).average().coerceAtLeast(1e-12)
        val volumeBase = data.dropLast(1).takeLast(20).map { it.volume }.average().coerceAtLeast(1e-12)
        val volumeRatio = last.volume / volumeBase

        val swingHigh = data.dropLast(3).takeLast(20).maxOf { it.high }
        val swingLow = data.dropLast(3).takeLast(20).minOf { it.low }
        val priorClose = data[data.lastIndex - 1].close
        val bullishBos = last.close > swingHigh && priorClose <= swingHigh
        val bearishBos = last.close < swingLow && priorClose >= swingLow

        val bullishSweep = last.low < swingLow && last.close > swingLow
        val bearishSweep = last.high > swingHigh && last.close < swingHigh

        var bullishFvg: FairValueGap? = null
        var bearishFvg: FairValueGap? = null
        for (i in max(2, data.lastIndex - 12)..data.lastIndex) {
            val a = data[i - 2]
            val c = data[i]
            if (c.low > a.high) bullishFvg = FairValueGap(SetupDirection.LONG, a.high, c.low, i)
            if (c.high < a.low) bearishFvg = FairValueGap(SetupDirection.SHORT, c.high, a.low, i)
        }

        val fast = data.takeLast(8).map { it.close }.average()
        val slow = data.takeLast(26).map { it.close }.average()
        val trend = when {
            fast > slow * 1.001 -> SetupDirection.LONG
            fast < slow * 0.999 -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val volatility = atrPct > 2.5 || ranges.takeLast(3).any { it > meanRange * 2.5 }
        val regime = when {
            volatility -> MarketRegime.HIGH_VOLATILITY
            trend == SetupDirection.LONG && fast > slow -> MarketRegime.TRENDING_UP
            trend == SetupDirection.SHORT && fast < slow -> MarketRegime.TRENDING_DOWN
            else -> MarketRegime.RANGING
        }

        var longScore = 0
        var shortScore = 0
        val longReasons = mutableListOf<String>()
        val shortReasons = mutableListOf<String>()
        if (trend == SetupDirection.LONG) { longScore += 20; longReasons += "Short-term trend is bullish" }
        if (trend == SetupDirection.SHORT) { shortScore += 20; shortReasons += "Short-term trend is bearish" }
        if (bullishBos) { longScore += 25; longReasons += "Bullish break of structure" }
        if (bearishBos) { shortScore += 25; shortReasons += "Bearish break of structure" }
        if (bullishSweep) { longScore += 20; longReasons += "Sell-side liquidity swept and reclaimed" }
        if (bearishSweep) { shortScore += 20; shortReasons += "Buy-side liquidity swept and rejected" }
        if (bullishFvg != null) { longScore += 15; longReasons += "Recent bullish fair-value gap" }
        if (bearishFvg != null) { shortScore += 15; shortReasons += "Recent bearish fair-value gap" }
        if (volumeRatio >= 1.5 && last.close > last.open) { longScore += 10; longReasons += "Bullish candle with elevated volume" }
        if (volumeRatio >= 1.5 && last.close < last.open) { shortScore += 10; shortReasons += "Bearish candle with elevated volume" }
        if (abs(last.close - last.open) / meanRange >= 1.5 && last.close > last.open) { longScore += 10; longReasons += "Bullish displacement candle" }
        if (abs(last.close - last.open) / meanRange >= 1.5 && last.close < last.open) { shortScore += 10; shortReasons += "Bearish displacement candle" }

        // Volatility is a risk penalty, not a directional signal.
        if (volatility) { longScore -= 15; shortScore -= 15 }
        val direction = when {
            longScore >= 40 && longScore > shortScore + 10 -> SetupDirection.LONG
            shortScore >= 40 && shortScore > longScore + 10 -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val score = when (direction) {
            SetupDirection.LONG -> longScore.coerceIn(0, 100)
            SetupDirection.SHORT -> shortScore.coerceIn(0, 100)
            SetupDirection.NEUTRAL -> max(longScore, shortScore).coerceIn(0, 100)
        }
        val reasons = when (direction) {
            SetupDirection.LONG -> longReasons
            SetupDirection.SHORT -> shortReasons
            SetupDirection.NEUTRAL -> listOf("No sufficiently dominant directional setup; do not force an entry") +
                (if (volatility) listOf("Elevated volatility detected; reduce risk or wait") else emptyList())
        }
        return IntelligenceResult(regime, direction, score, reasons, bullishFvg, bearishFvg,
            bullishSweep, bearishSweep, bullishBos, bearishBos, atrPct, volumeRatio)
    }

    private fun emptyResult() = IntelligenceResult(
        MarketRegime.INSUFFICIENT_DATA, SetupDirection.NEUTRAL, 0,
        listOf("At least 30 valid candles are required"), null, null,
        false, false, false, false, 0.0, 0.0
    )
}


/** Result of requiring independent timeframe confluence before an automated order can be considered. */
data class MultiTimeframeDecision(
    val allowed: Boolean,
    val direction: SetupDirection,
    val reasons: List<String>
)

/**
 * Fail-closed multi-timeframe gate. Fast and intermediate timeframes must agree; a sufficiently directional
 * higher-timeframe result may veto but a neutral higher timeframe does not invent a direction.
 */
object MultiTimeframeIntelligenceGate {
    fun evaluate(
        fiveMinute: IntelligenceResult,
        fifteenMinute: IntelligenceResult,
        oneHour: IntelligenceResult,
        minimumScore: Int
    ): MultiTimeframeDecision {
        val reasons = mutableListOf<String>()
        if (minimumScore !in 1..100) reasons += "Invalid minimum intelligence score"
        if (fiveMinute.regime == MarketRegime.INSUFFICIENT_DATA ||
            fifteenMinute.regime == MarketRegime.INSUFFICIENT_DATA) {
            reasons += "Insufficient 5m or 15m candle history"
        }
        if (oneHour.regime == MarketRegime.INSUFFICIENT_DATA) {
            reasons += "Insufficient 1h candle history"
        }
        if (fiveMinute.direction == SetupDirection.NEUTRAL ||
            fiveMinute.direction != fifteenMinute.direction) {
            reasons += "5m and 15m directional signals do not agree"
        }
        if (fiveMinute.score < minimumScore || fifteenMinute.score < minimumScore) {
            reasons += "5m or 15m confluence score is below the required threshold"
        }
        if (oneHour.regime != MarketRegime.INSUFFICIENT_DATA &&
            oneHour.direction != SetupDirection.NEUTRAL &&
            oneHour.direction != fiveMinute.direction) {
            reasons += "1h structure contradicts the entry direction"
        }
        // Volatility is treated as an opportunity in profit-first scalping, not an automatic veto.
        // Fast/intermediate direction agreement and executable order protection remain required.
        return MultiTimeframeDecision(
            allowed = reasons.isEmpty(),
            direction = if (reasons.isEmpty()) fiveMinute.direction else SetupDirection.NEUTRAL,
            reasons = reasons
        )
    }
}
