package com.scalper.bot.trading

/** The single exchange the bots may trade on. Every order path and the market scanner consult this. */
object ExchangePolicy {
    const val ONLY_EXCHANGE = "bitget"
    const val LABEL = "Bitget"

    fun allowed(exchange: String?): Boolean = exchange?.trim()?.equals(ONLY_EXCHANGE, ignoreCase = true) == true

    fun rejection(exchange: String?): String =
        "${exchange?.takeIf { it.isNotBlank() } ?: "This exchange"} is not allowed: trading is restricted to $LABEL."
}
