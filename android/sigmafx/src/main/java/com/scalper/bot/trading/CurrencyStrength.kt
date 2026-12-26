package com.scalper.bot.trading

/**
 * Relative strength of each currency from the daily moves of the major pairs ("EUR/USD_CHANGE_PCT"). A pair that rose
 * counts for its base and against its quote; each currency is the average over the pairs it appears in. Pure Kotlin.
 */
object CurrencyStrength {
    private val KEY = Regex("^([A-Z]{3})/([A-Z]{3})_CHANGE_PCT$")

    fun of(markets: Map<String, Double>): Map<String, Double> {
        val sum = HashMap<String, Double>()
        val count = HashMap<String, Int>()
        for ((key, change) in markets) {
            val match = KEY.find(key) ?: continue
            if (!change.isFinite()) continue
            val (base, quote) = match.destructured
            sum[base] = (sum[base] ?: 0.0) + change
            sum[quote] = (sum[quote] ?: 0.0) - change
            count[base] = (count[base] ?: 0) + 1
            count[quote] = (count[quote] ?: 0) + 1
        }
        return sum.mapValues { (currency, total) -> total / count.getValue(currency) }
    }

    /** Strongest first. */
    fun ranked(markets: Map<String, Double>): List<Pair<String, Double>> =
        of(markets).toList().sortedByDescending { it.second }

    /** Strength of [base] minus strength of [quote], or null when either currency has no data. */
    fun bias(markets: Map<String, Double>, base: String, quote: String): Double? {
        val strength = of(markets)
        val b = strength[base] ?: return null
        val q = strength[quote] ?: return null
        return b - q
    }
}
