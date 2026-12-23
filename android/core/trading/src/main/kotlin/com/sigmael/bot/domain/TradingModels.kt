package com.sigmael.bot.domain

enum class MarketRegime { TRENDING, RANGING, VOLATILE, UNKNOWN }
enum class StrategyMaturity { UNPROVEN, PROMISING, VALIDATED, FAILED }
enum class TradeDirection { LONG, SHORT, NEUTRAL }
enum class TradingEnvironment { INTERNAL_PAPER, EXCHANGE_TESTNET, LIVE }

data class MarketBar(
    val openedAtMillis: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
) {
    fun isValid(): Boolean =
        listOf(open, high, low, close, volume).all { it.isFinite() } &&
            open > 0.0 && high > 0.0 && low > 0.0 && close > 0.0 &&
            volume >= 0.0 && high >= maxOf(open, close, low) &&
            low <= minOf(open, close, high)
}

data class MarketSnapshot(
    val symbol: String,
    val timeframe: String,
    val provider: String,
    val bars: List<MarketBar>,
    val receivedAtMillis: Long,
    val maxAgeMillis: Long
) {
    fun isFresh(nowMillis: Long): Boolean {
        val latestBar = bars.filter { it.isValid() }.maxOfOrNull { it.openedAtMillis } ?: return false
        return symbol.isNotBlank() && provider.isNotBlank() && maxAgeMillis > 0L &&
            receivedAtMillis <= nowMillis && nowMillis - receivedAtMillis <= maxAgeMillis &&
            latestBar <= nowMillis && nowMillis - latestBar <= maxAgeMillis
    }
}

data class AgentVote(
    val agentId: String,
    val role: String,
    val direction: TradeDirection,
    val confidence: Double,
    val rationale: String,
    val createdAtMillis: Long,
    val veto: Boolean = false
) {
    fun hasValidConfidence(): Boolean = confidence.isFinite() && confidence in 0.0..1.0
}

data class PositionSnapshot(
    val symbol: String,
    val direction: TradeDirection,
    val quantity: Double,
    val averageEntryPrice: Double?,
    val markPrice: Double?,
    val unrealizedPnl: Double?,
    val markIsStale: Boolean,
    val updatedAtMillis: Long
)

data class PortfolioSnapshot(
    val environment: TradingEnvironment,
    val positions: List<PositionSnapshot>,
    val openOrderCount: Int,
    val receivedAtMillis: Long
)
