package com.sigmael.bot.domain.intel

import com.sigmael.bot.domain.MarketBar
import com.sigmael.bot.domain.TradeDirection
import kotlin.math.abs
import kotlin.math.max

/** Deterministic, explainable candle setup scoring. It scores a setup and never places an order. */
enum class SetupRegime { TRENDING_UP, TRENDING_DOWN, RANGING, HIGH_VOLATILITY, INSUFFICIENT_DATA }

data class FairValueGap(val direction: TradeDirection, val lower: Double, val upper: Double, val candleIndex: Int)
data class IntelligenceResult(
    val regime: SetupRegime,
    val direction: TradeDirection,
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
    fun analyze(candles: List<MarketBar>): IntelligenceResult {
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
            if (c.low > a.high) bullishFvg = FairValueGap(TradeDirection.LONG, a.high, c.low, i)
            if (c.high < a.low) bearishFvg = FairValueGap(TradeDirection.SHORT, c.high, a.low, i)
        }

        val fast = data.takeLast(8).map { it.close }.average()
        val slow = data.takeLast(26).map { it.close }.average()
        val trend = when {
            fast > slow * 1.001 -> TradeDirection.LONG
            fast < slow * 0.999 -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val volatility = atrPct > 2.5 || ranges.takeLast(3).any { it > meanRange * 2.5 }
        val regime = when {
            volatility -> SetupRegime.HIGH_VOLATILITY
            trend == TradeDirection.LONG && fast > slow -> SetupRegime.TRENDING_UP
            trend == TradeDirection.SHORT && fast < slow -> SetupRegime.TRENDING_DOWN
            else -> SetupRegime.RANGING
        }

        var longScore = 0
        var shortScore = 0
        val longReasons = mutableListOf<String>()
        val shortReasons = mutableListOf<String>()
        if (trend == TradeDirection.LONG) { longScore += 20; longReasons += "Short-term trend is bullish" }
        if (trend == TradeDirection.SHORT) { shortScore += 20; shortReasons += "Short-term trend is bearish" }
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
            longScore >= 40 && longScore > shortScore + 10 -> TradeDirection.LONG
            shortScore >= 40 && shortScore > longScore + 10 -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val score = when (direction) {
            TradeDirection.LONG -> longScore.coerceIn(0, 100)
            TradeDirection.SHORT -> shortScore.coerceIn(0, 100)
            TradeDirection.NEUTRAL -> max(longScore, shortScore).coerceIn(0, 100)
        }
        val reasons = when (direction) {
            TradeDirection.LONG -> longReasons
            TradeDirection.SHORT -> shortReasons
            TradeDirection.NEUTRAL -> listOf("No sufficiently dominant directional setup; do not force an entry") +
                (if (volatility) listOf("Elevated volatility detected; reduce risk or wait") else emptyList())
        }
        return IntelligenceResult(regime, direction, score, reasons, bullishFvg, bearishFvg,
            bullishSweep, bearishSweep, bullishBos, bearishBos, atrPct, volumeRatio)
    }

    private fun emptyResult() = IntelligenceResult(
        SetupRegime.INSUFFICIENT_DATA, TradeDirection.NEUTRAL, 0,
        listOf("At least 30 valid candles are required"), null, null,
        false, false, false, false, 0.0, 0.0
    )
}
