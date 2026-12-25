package com.sigmael.bot.domain

/**
 * Canonical native-app allowlist. The Worker remains the authoritative execution gate;
 * this client-side rule prevents retired or unrelated markets appearing in the Android UI.
 */
object TradeRules {
    val PORTFOLIO_SYMBOLS: List<String> = listOf("XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT")
    private val allowedPortfolioSymbols = PORTFOLIO_SYMBOLS.toSet()

    fun isAllowedPortfolioSymbol(symbol: String): Boolean =
        symbol.trim().uppercase() in allowedPortfolioSymbols

    fun portfolioSymbols(): Set<String> = allowedPortfolioSymbols
}
