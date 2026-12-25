package com.sigmael.bot.domain

/**
 * Canonical native-app allowlist. The Worker remains the authoritative execution gate;
 * this client-side rule prevents retired or unrelated markets appearing in the Android UI.
 */
object TradeRules {
    private val allowedPortfolioSymbols = setOf("XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT")

    fun isAllowedPortfolioSymbol(symbol: String): Boolean =
        symbol.trim().uppercase() in allowedPortfolioSymbols

    fun portfolioSymbols(): Set<String> = allowedPortfolioSymbols
}
