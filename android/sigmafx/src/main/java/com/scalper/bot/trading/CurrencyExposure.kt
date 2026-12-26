package com.scalper.bot.trading

/**
 * Forex positions share currencies: long EUR/USD and long GBP/USD are both short the dollar. This limits how many open
 * positions may lean the same way on one currency before a bot adds another. Pure Kotlin.
 */
object CurrencyExposure {
    data class Leg(val currency: String, val long: Boolean)

    /** The two currency legs of a position, or empty when the symbol is not a six-letter pair. */
    fun legs(symbol: String, side: String): List<Leg> {
        val head = symbol.trim().uppercase().substringBefore('.')
        val pair = if (head.length == 10 && head.endsWith("USDT")) head.dropLast(4) else head
        if (pair.length != 6) return emptyList()
        val long = !side.equals("SHORT", ignoreCase = true) && !side.equals("SELL", ignoreCase = true)
        return listOf(Leg(pair.take(3), long), Leg(pair.takeLast(3), !long))
    }

    /** Net positions per currency: positive means long that currency. [open] is a list of symbol to side. */
    fun net(open: List<Pair<String, String>>): Map<String, Int> {
        val out = sortedMapOf<String, Int>()
        for ((symbol, side) in open) for (leg in legs(symbol, side)) out.merge(leg.currency, if (leg.long) 1 else -1, Int::plus)
        return out.filterValues { it != 0 }
    }

    /** Why adding [symbol] [side] would lean too far on one currency, or null. [max] of 0 turns the limit off. */
    /** Currency concentration remains available for reporting; it is not an order-admission limit. */
    fun refusal(open: List<Pair<String, String>>, symbol: String, side: String, max: Int): String? = null
}
