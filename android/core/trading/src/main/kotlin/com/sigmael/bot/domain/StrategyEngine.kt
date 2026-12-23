package com.sigmael.bot.domain

enum class StrategySignal { LONG, SHORT, FLAT }

data class StrategyParameters(
    val fastEmaPeriod: Int = 9,
    val slowEmaPeriod: Int = 21,
    val minimumTrendStrength: Double = 0.0
) {
    init {
        require(fastEmaPeriod >= 2)
        require(slowEmaPeriod > fastEmaPeriod)
        require(minimumTrendStrength.isFinite() && minimumTrendStrength in 0.0..1.0)
    }
}

data class StrategyDecision(
    val signal: StrategySignal,
    val evaluatedAtMillis: Long,
    val referencePrice: Double,
    val fastEma: Double?,
    val slowEma: Double?,
    val rationale: String,
    val executionEligible: Boolean = false
)

/**
 * Deterministic, read-only EMA trend strategy.
 * Decisions are derived from completed candles and are never execution permission.
 */
object StrategyEngine {
    fun evaluate(bars: List<MarketBar>, parameters: StrategyParameters = StrategyParameters()): StrategyDecision {
        val valid = bars.filter { it.isValid() }.distinctBy { it.openedAtMillis }.sortedBy { it.openedAtMillis }
        val minimum = parameters.slowEmaPeriod
        if (valid.size < minimum) {
            return StrategyDecision(
                StrategySignal.FLAT, valid.lastOrNull()?.openedAtMillis ?: 0L,
                valid.lastOrNull()?.close ?: 0.0, null, null,
                "Insufficient validated completed candles."
            )
        }
        val closes = valid.map { it.close }
        val fast = TechnicalIndicators.ema(closes, parameters.fastEmaPeriod).lastOrNull()
        val slow = TechnicalIndicators.ema(closes, parameters.slowEmaPeriod).lastOrNull()
        val last = valid.last()
        val strength = if (slow != null && slow != 0.0 && fast != null) kotlin.math.abs(fast - slow) / kotlin.math.abs(slow) else 0.0
        val signal = when {
            fast == null || slow == null || strength < parameters.minimumTrendStrength -> StrategySignal.FLAT
            fast > slow && last.close > fast -> StrategySignal.LONG
            fast < slow && last.close < fast -> StrategySignal.SHORT
            else -> StrategySignal.FLAT
        }
        val rationale = when (signal) {
            StrategySignal.LONG -> "Completed-candle bullish EMA alignment; price and fast EMA are above slow EMA."
            StrategySignal.SHORT -> "Completed-candle bearish EMA alignment; price and fast EMA are below slow EMA."
            StrategySignal.FLAT -> "Trend alignment is mixed or below the configured strength threshold."
        }
        return StrategyDecision(signal, last.openedAtMillis, last.close, fast, slow, rationale)
    }
}
