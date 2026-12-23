package com.sigmael.bot.domain

enum class ResearchStrategyType { EMA_TREND, RSI_MEAN_REVERSION, DONCHIAN_BREAKOUT }

data class StrategyCatalogParameters(
    val ema: StrategyParameters = StrategyParameters(),
    val rsiPeriod: Int = 14,
    val rsiOversold: Double = 30.0,
    val rsiOverbought: Double = 70.0,
    val breakoutLookback: Int = 20
) {
    init {
        require(rsiPeriod > 0)
        require(rsiOversold.isFinite() && rsiOverbought.isFinite())
        require(rsiOversold in 1.0..49.0 && rsiOverbought in 51.0..99.0)
        require(breakoutLookback >= 2)
    }
}

/** Deterministic, read-only implementations of the native research strategy catalogue. */
object StrategyCatalog {
    fun evaluate(
        type: ResearchStrategyType,
        bars: List<MarketBar>,
        parameters: StrategyCatalogParameters = StrategyCatalogParameters()
    ): StrategyDecision {
        val valid = bars.filter { it.isValid() }.distinctBy { it.openedAtMillis }.sortedBy { it.openedAtMillis }
        val last = valid.lastOrNull()
            ?: return StrategyDecision(StrategySignal.FLAT, 0L, 0.0, null, null, "No valid market bars.")
        return when (type) {
            ResearchStrategyType.EMA_TREND -> StrategyEngine.evaluate(valid, parameters.ema)
            ResearchStrategyType.RSI_MEAN_REVERSION -> {
                val rsi = TechnicalIndicators.rsi(valid.map { it.close }, parameters.rsiPeriod).lastOrNull()
                val previous = valid.getOrNull(valid.lastIndex - 1)
                val signal = when {
                    rsi == null || previous == null -> StrategySignal.FLAT
                    rsi <= parameters.rsiOversold && last.close > previous.close -> StrategySignal.LONG
                    rsi >= parameters.rsiOverbought && last.close < previous.close -> StrategySignal.SHORT
                    else -> StrategySignal.FLAT
                }
                StrategyDecision(signal, last.openedAtMillis, last.close, rsi, null,
                    if (rsi == null) "Insufficient bars for RSI." else "RSI mean-reversion threshold and candle confirmation evaluated.")
            }
            ResearchStrategyType.DONCHIAN_BREAKOUT -> {
                val history = valid.dropLast(1).takeLast(parameters.breakoutLookback)
                val signal = if (history.size < parameters.breakoutLookback) StrategySignal.FLAT
                    else when {
                        last.close > history.maxOf { it.high } -> StrategySignal.LONG
                        last.close < history.minOf { it.low } -> StrategySignal.SHORT
                        else -> StrategySignal.FLAT
                    }
                StrategyDecision(signal, last.openedAtMillis, last.close, null, null,
                    if (history.size < parameters.breakoutLookback) "Insufficient bars for Donchian breakout."
                    else "Close compared with prior completed-candle channel.")
            }
        }
    }
}
