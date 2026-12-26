package com.scalper.bot.agents

import com.scalper.bot.AppGraph
import com.scalper.bot.trading.TradingUniverse

/** Used by the Trade loop and Agents tab. Returns null when real, validated candles are unavailable; synthetic candles are never substituted. */
object AgentCycleRunner {
    /** Dedicated FX Day Trading path; requires real closed candles and sends orders only through the Live exchange execution pipeline. */
    suspend fun runForex(symbol: String, capitalUsd: Double, leverage: Int): ForexCycleReport? =
        ForexAgentCycleRunner.run(symbol, capitalUsd, leverage)

    /** Independent candle-confirmed Bitget CFD Forex Scalp department. */
    suspend fun runForexScalp(@Suppress("UNUSED_PARAMETER") symbol: String, @Suppress("UNUSED_PARAMETER") capitalUsd: Double, @Suppress("UNUSED_PARAMETER") leverage: Int): ForexScalpCycleReport? = null

    suspend fun backtestAllForexPairs() = ForexValidationRunner.backtestAll()
    suspend fun forwardTestAllForexPairs() = ForexValidationRunner.forwardTestAll()

    /** Legacy generic multi-strategy cycle is disabled; new entries use runForex() and the GBPUSD MTF strategy only. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun run(
        symbol: String,
        broker: String,
        capitalUsd: Double,
        leverage: Int,
        leadAgent: String,
        interval: String = "5m"
    ): CycleReport? = null
}
