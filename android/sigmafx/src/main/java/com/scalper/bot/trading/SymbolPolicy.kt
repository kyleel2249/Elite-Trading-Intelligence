package com.scalper.bot.trading

/**
 * Order-level guard used by [SafetyGate] and the market scanner. It follows the user's pair selection
 * ([TradingUniverse]); GBP/USD until the user changes it.
 */
object SymbolPolicy {
    fun allowed(symbol: String?): Boolean = symbol != null && TradingUniverse.allows(symbol)

    fun rejection(symbol: String?): String =
        TradingUniverse.rejection(symbol?.takeIf { it.isNotBlank() } ?: "This symbol")
}
