package com.sigmael.bot.domain

enum class SignalBias { BULLISH, BEARISH, NEUTRAL }
enum class SignalRegime { TRENDING, RANGING, HIGH_VOLATILITY, INSUFFICIENT_DATA }

data class TechnicalAssessment(
    val bias: SignalBias,
    val regime: SignalRegime,
    val latestClose: Double?,
    val fastEma: Double?,
    val slowEma: Double?,
    val rsi: Double?,
    val atr: Double?,
    val confidence: Double,
    val reasons: List<String>,
    val isTradeAuthorization: Boolean = false
)

/**
 * Deterministic chart-analysis helper migrated to Kotlin.
 *
 * It deliberately emits analytical context only. It is not an order signal,
 * has no broker access, and can never override the server-side Risk Manager.
 */
object TechnicalSignalEngine {
    fun assess(bars: List<MarketBar>, fastPeriod: Int = 9, slowPeriod: Int = 21, rsiPeriod: Int = 14, atrPeriod: Int = 14): TechnicalAssessment {
        require(fastPeriod > 0 && slowPeriod > fastPeriod && rsiPeriod > 0 && atrPeriod > 0)
        val valid = bars.filter { it.isValid() }.sortedBy { it.openedAtMillis }
        if (valid.size < maxOf(slowPeriod, rsiPeriod + 1, atrPeriod)) {
            return TechnicalAssessment(
                SignalBias.NEUTRAL, SignalRegime.INSUFFICIENT_DATA,
                valid.lastOrNull()?.close, null, null, null, null, 0.0,
                listOf("Insufficient validated candles for the configured indicator windows.")
            )
        }
        val closes = valid.map { it.close }
        val fast = TechnicalIndicators.ema(closes, fastPeriod).lastOrNull() ?: null
        val slow = TechnicalIndicators.ema(closes, slowPeriod).lastOrNull() ?: null
        val rsi = TechnicalIndicators.rsi(closes, rsiPeriod).lastOrNull() ?: null
        val atr = TechnicalIndicators.atr(valid, atrPeriod).lastOrNull() ?: null
        val close = closes.last()
        val previousFast = TechnicalIndicators.ema(closes.dropLast(1), fastPeriod).lastOrNull() ?: fast
        val previousSlow = TechnicalIndicators.ema(closes.dropLast(1), slowPeriod).lastOrNull() ?: slow
        val reasons = mutableListOf<String>()
        val bias = when {
            fast != null && slow != null && fast > slow && close > fast -> {
                reasons += "Price is above the fast EMA and the fast EMA is above the slow EMA."
                SignalBias.BULLISH
            }
            fast != null && slow != null && fast < slow && close < fast -> {
                reasons += "Price is below the fast EMA and the fast EMA is below the slow EMA."
                SignalBias.BEARISH
            }
            else -> {
                reasons += "EMA and price alignment is mixed; directional bias is neutral."
                SignalBias.NEUTRAL
            }
        }
        if (previousFast != null && previousSlow != null && fast != null && slow != null) {
            if (previousFast <= previousSlow && fast > slow) reasons += "Fast EMA crossed above slow EMA in the latest window."
            if (previousFast >= previousSlow && fast < slow) reasons += "Fast EMA crossed below slow EMA in the latest window."
        }
        if (rsi != null) reasons += "RSI($rsiPeriod) = ${"%.1f".format(java.util.Locale.US, rsi)}."
        val atrRatio = if (close > 0.0 && atr != null) atr / close else null
        val regime = when {
            atrRatio != null && atrRatio >= 0.025 -> SignalRegime.HIGH_VOLATILITY
            bias != SignalBias.NEUTRAL -> SignalRegime.TRENDING
            else -> SignalRegime.RANGING
        }
        val alignment = if (bias == SignalBias.NEUTRAL) 0.25 else 0.55
        val momentum = when {
            bias == SignalBias.BULLISH && rsi != null && rsi in 50.0..70.0 -> 0.2
            bias == SignalBias.BEARISH && rsi != null && rsi in 30.0..50.0 -> 0.2
            else -> 0.0
        }
        val volatilityPenalty = if (regime == SignalRegime.HIGH_VOLATILITY) 0.15 else 0.0
        val confidence = (alignment + momentum - volatilityPenalty).coerceIn(0.0, 0.75)
        reasons += "This assessment is informational only and does not authorize an order."
        return TechnicalAssessment(bias, regime, close, fast, slow, rsi, atr, confidence, reasons)
    }
}
