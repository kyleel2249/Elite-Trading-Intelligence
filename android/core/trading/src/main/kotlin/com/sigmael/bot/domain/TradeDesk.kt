package com.sigmael.bot.domain

/** Pure rules for phone order entry. The Worker re-checks every order; these stop obvious mistakes before sending. */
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
        append(mode.name).append(' ').append(side.uppercase()).append(' ').append(quantity).append(' ').append(symbol).append(' ').append(type)
        if (limit) append(" @ ").append(limitPrice)
        // Demo sells close holdings, so the Worker accepts no protective levels on them.
        if (mode == DeskMode.LIVE || buy) {
            stopLoss?.let { append(" · SL ").append(it) }
            takeProfit?.let { append(" · TP ").append(it) }
        }
    }
}

object TradeRules {
    private val pair = Regex("[A-Z0-9]{5,20}")

    private const val CURRENCY = "(EUR|GBP|USD|JPY|AUD|NZD|CAD|CHF|SGD|HKD|CNH|SEK|NOK|MXN|ZAR|TRY|PLN|BRL)"
    private val forex = Regex("^$CURRENCY(?!\\1)${CURRENCY}USDT$")

    /** Bitget forex perpetuals known at build time; more are picked up from Bitget's contract list. */
    val FOREX_PERPETUALS = listOf("EURUSDUSDT", "GBPUSDUSDT", "USDJPYUSDT", "USDBRLUSDT")

    /** Commodity futures as contract to label. Mirrors worker/trade-desk/instruments.ts. */
    val COMMODITY_PERPETUALS = listOf(
        "XAUUSDT" to "Gold", "XAGUSDT" to "Silver", "XPTUSDT" to "Platinum", "XPDUSDT" to "Palladium",
        "COPPERUSDT" to "Copper", "CLUSDT" to "WTI crude", "BZUSDT" to "Brent crude", "NATGASUSDT" to "Natural gas"
    )

    private val aliases: Map<String, String> = buildMap {
        fun add(symbol: String, vararg names: String) = names.forEach { put(it, symbol) }
        add("XAUUSDT", "XAU", "XAUUSD", "GOLD")
        add("XAGUSDT", "XAG", "XAGUSD", "SILVER")
        add("XPTUSDT", "XPT", "XPTUSD", "PLATINUM")
        add("XPDUSDT", "XPD", "XPDUSD", "PALLADIUM")
        add("COPPERUSDT", "COPPER", "XCU", "XCUUSD", "HG")
        add("CLUSDT", "CL", "WTI", "USOIL", "CRUDE", "OIL")
        add("BZUSDT", "BZ", "BRENT", "UKOIL")
        add("NATGASUSDT", "NATGAS", "NG", "NGAS", "GAS")
    }

    fun isForex(symbol: String): Boolean = forex.matches(symbol)

    /** Accepts "btcusdt", "BTC/USDT" or a bare forex pair such as "EUR/USD". */
    fun normalizePair(input: String): String? {
        val cleaned = input.uppercase().filterNot { it == '/' || it == '-' || it == '_' || it.isWhitespace() }
        val symbol = aliases[cleaned] ?: if (isForex(cleaned + "USDT")) cleaned + "USDT" else cleaned
        return symbol.takeIf { pair.matches(it) }
    }

    fun positive(text: String): Double? = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

    /** First reason the ticket must not be sent, or null. [marketPrice] is required to check live protective levels. */
    fun problem(ticket: OrderTicket, marketPrice: Double? = null): String? {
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

    /** "eti" + hex, the format the Worker accepts for both demo and live order IDs. */
    fun clientOrderId(random: ByteArray): String {
        require(random.size in 4..16) { "need 4 to 16 random bytes" }
        return "eti" + random.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
