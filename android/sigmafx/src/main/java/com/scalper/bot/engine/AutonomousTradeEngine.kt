package com.scalper.bot.engine

import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.trading.TradingUniverse
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.max
import kotlin.random.Random

data class TradableCandidate(
    val symbol: String,
    val broker: String,
    val marketType: String,
    val price: Double,
    val spreadScoreOk: Boolean,
    val regimeFavorable: Boolean,
    val signal: TradeSignalType,
    val confidence: Int,
    val fundingOrSwapInfo: String
)

data class ActiveScalpPosition(
    val id: String,
    val symbol: String,
    val broker: String,
    val side: String,
    val botName: String,
    val allocatedCapitalUsd: Double,
    val entryPrice: Double,
    val currentPrice: Double,
    val stopLossPrice: Double,
    val takeProfitPrice: Double,
    val unrealizedPnlUsd: Double,
    val capitalProtected: Boolean = false
)

data class AutonomousTradeState(
    val isAutoExecutionEnabled: Boolean = false,
    val isWeekendBlocked: Boolean = false,
    val selectedCapitalUsd: Double = 1.0,
    val leverage: Int = 20,
    val marginMode: String = "Cross",
    val orderType: String = "Market",
    val tpSlEnabled: Boolean = true,
    val tpPercent: Double = 0.45,
    val slPercent: Double = 0.20,
    val protectCapitalMode: Boolean = false,
    val activeBot: ScalperBotPersona = ScalperBotPersona.CIPHER,
    val activeAlphaAgent: AlphaAgentPersona = AlphaAgentPersona.ATLAS,
    val currentlySelectedPair: String = "GBPUSDUSDT",
    val currentlySelectedBroker: String = "Bitget",
    val activePosition: ActiveScalpPosition? = null,
    val statusBanner: String = "Standby • Profit-first aggressive scalping active"
)

object AutonomousTradeEngine {
    private val sequence = java.util.concurrent.atomic.AtomicLong()

    fun isWeekend(date: LocalDate = LocalDate.now()): Boolean {
        return date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
    }

    fun scanAndPickRandomPair(
        candidates: List<TradableCandidate>,
        rng: Random = Random.Default
    ): TradableCandidate? {
        val favorable = candidates.filter {
            TradingUniverse.allows(it.symbol) && it.spreadScoreOk && it.regimeFavorable && it.signal != TradeSignalType.NONE
        }
        if (favorable.isEmpty()) return null
        return favorable[rng.nextInt(favorable.size)]
    }

    fun openScalpPosition(
        state: AutonomousTradeState,
        candidate: TradableCandidate,
        side: String
    ): ActiveScalpPosition {
        require(TradingUniverse.allows(candidate.symbol)) { TradingUniverse.rejection(candidate.symbol) }
        val safeCapital = max(1.0, state.selectedCapitalUsd)
        val tpFactor = state.tpPercent / 100.0
        val slFactor = state.slPercent / 100.0

        val isLong = side == "LONG"
        val slPrice = if (isLong) {
            candidate.price * (1.0 - slFactor)
        } else {
            candidate.price * (1.0 + slFactor)
        }
        val tpPrice = if (isLong) {
            candidate.price * (1.0 + tpFactor)
        } else {
            candidate.price * (1.0 - tpFactor)
        }

        val opened = ActiveScalpPosition(
            id = "SCALP-${System.currentTimeMillis()}-${candidate.symbol}-${sequence.incrementAndGet()}",
            symbol = candidate.symbol,
            broker = candidate.broker,
            side = side,
            botName = state.activeBot.botName,
            allocatedCapitalUsd = safeCapital,
            entryPrice = candidate.price,
            currentPrice = candidate.price,
            stopLossPrice = slPrice,
            takeProfitPrice = tpPrice,
            unrealizedPnlUsd = 0.0,
            capitalProtected = state.protectCapitalMode
        )
        // Tell the Live Floor a real position just opened.
        AgentActivityBus.positionOpened(
            id = opened.id,
            symbol = opened.symbol,
            broker = opened.broker,
            side = side,
            entry = opened.entryPrice,
            takeProfit = tpPrice,
            stopLoss = slPrice,
            capitalUsd = safeCapital,
            leverage = state.leverage
        )
        return opened
    }
}
