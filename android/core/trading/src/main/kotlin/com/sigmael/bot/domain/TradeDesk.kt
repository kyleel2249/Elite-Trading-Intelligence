package com.sigmael.bot.domain

/** Pure rules for phone order entry. The Worker independently enforces the same portfolio allowlist. */
enum class DeskMode(val wire: String) { DEMO("demo"), LIVE("live") }

enum class DeskStyle(val wire: String, val interval: String, val label: String) {
    SCALPING("scalping", "1m", "Scalping 1m"),
    DAY_TRADING("day_trading", "15m", "Day trading 15m")
}

data class OrderTicket(
    val symbol: String,
    val mode: DeskMode,
    val buy: Boolean,
    val limit: Boolean,
    val quantity: Double?,
    val limitPrice: Double?,
    val stopLoss: Double?,
    val takeProfit: Double?
) {
    val side: String get() = if (buy) "buy" else "sell"
    val type: String get() = if (limit) "limit" else "market"

    fun summary(): String = buildString {
        append(if (mode == DeskMode.DEMO) "PAPER" else "LIVE").append(' ').append(side.uppercase()).append(' ').append(quantity).append(' ').append(symbol).append(' ').append(type)
        if (limit) append(" @ ").append(limitPrice)
        if (mode == DeskMode.LIVE || buy) {
            stopLoss?.let { append(" · SL ").append(it) }
            takeProfit?.let { append(" · TP ").append(it) }
        }
    }
}

data class TradingPortfolioAssignment(
    val symbol: String,
    val label: String,
    val strategy: String,
    val dayTraderAgentId: String,
    val scalperAgentId: String
)

object TradeRules {
    /** Single native source of truth for the three portfolio/strategy/agent assignments. */
    val PORTFOLIOS = listOf(
        TradingPortfolioAssignment("XAUUSDT", "Gold", "intraday", "gold_day_long", "gold_scalper_short"),
        TradingPortfolioAssignment("GBPUSDUSDT", "GBP", "swing", "gbp_day_long", "gbp_scalper_short"),
        TradingPortfolioAssignment("EURUSDUSDT", "EUR", "position", "eur_day_long", "eur_scalper_short")
    )
    val PORTFOLIO_SYMBOLS = PORTFOLIOS.map { it.symbol }
    val FOREX_PERPETUALS = listOf("EURUSDUSDT", "GBPUSDUSDT")
    val COMMODITY_PERPETUALS = listOf("XAUUSDT" to "Gold")

    fun portfolioFor(symbol: String): TradingPortfolioAssignment? =
        PORTFOLIOS.firstOrNull { it.symbol == symbol.trim().uppercase() }

    fun strategyFor(symbol: String): String? = portfolioFor(symbol)?.strategy

    /** A buy belongs to the long-only day trader; a sell belongs to the short-only scalper. */
    fun agentFor(symbol: String, buy: Boolean): String? = portfolioFor(symbol)?.let {
        if (buy) it.dayTraderAgentId else it.scalperAgentId
    }

    private val aliases = mapOf(
        "XAU" to "XAUUSDT", "XAUUSD" to "XAUUSDT", "GOLD" to "XAUUSDT",
        "GBPUSD" to "GBPUSDUSDT", "EURUSD" to "EURUSDUSDT"
    )

    fun isAllowedPortfolioSymbol(symbol: String): Boolean = symbol.trim().uppercase() in PORTFOLIO_SYMBOLS
    fun isForex(symbol: String): Boolean = symbol in FOREX_PERPETUALS

    /** Normalizes only the three enabled portfolios; all other instruments are refused. */
    fun normalizePair(input: String): String? {
        val cleaned = input.uppercase().filterNot { it == '/' || it == '-' || it == '_' || it.isWhitespace() }
        val symbol = aliases[cleaned] ?: cleaned
        return symbol.takeIf(::isAllowedPortfolioSymbol)
    }

    fun positive(text: String): Double? = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

    /** First reason the ticket must not be sent, or null. */
    fun problem(ticket: OrderTicket, marketPrice: Double? = null): String? {
        if (!isAllowedPortfolioSymbol(ticket.symbol)) return "Only Gold, GBP and EUR portfolios are enabled."
        if (ticket.quantity == null) return "Enter a quantity."
        if (ticket.limit && ticket.limitPrice == null) return "Enter a limit price."
        if (ticket.mode == DeskMode.LIVE) {
            val stop = ticket.stopLoss ?: return "Live orders need a stop loss."
            val target = ticket.takeProfit ?: return "Live orders need a take profit."
            if (marketPrice != null) {
                val stopOk = if (ticket.buy) stop < marketPrice else stop > marketPrice
                val targetOk = if (ticket.buy) target > marketPrice else target < marketPrice
                if (!stopOk) return if (ticket.buy) "Stop loss must be below the market price." else "Stop loss must be above the market price."
                if (!targetOk) return if (ticket.buy) "Take profit must be above the market price." else "Take profit must be below the market price."
            }
        }
        return null
    }

    /** "eti" + hex, the format the Worker accepts for both paper and live order IDs. */
    fun clientOrderId(random: ByteArray): String {
        require(random.size in 4..16) { "need 4 to 16 random bytes" }
        return "eti" + random.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
