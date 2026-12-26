package com.scalper.bot.lab

/**
 * Which of the selected forex pairs a Strategy Lab run actually tested, and why the others were not.
 * The lab is forex-only: this makes it visible whether every selected forex pair (USDT forex perpetuals and Bitget forex
 * CFDs) was really backtested, instead of a pair quietly dropping out because its candles were unavailable.
 */
data class ForexCoverage(
    val selected: List<String>,
    val tested: List<String>,
    val skipped: Map<String, String>,
) {
    val complete: Boolean get() = selected.isNotEmpty() && skipped.isEmpty()

    fun summary(maxShown: Int = 3): String {
        if (selected.isEmpty()) return "Forex coverage: no forex pairs are selected, so nothing was tested."
        val head = "Forex coverage: ${tested.size}/${selected.size} selected pair${if (selected.size == 1) "" else "s"} tested."
        if (skipped.isEmpty()) return head
        val shown = skipped.entries.take(maxShown).joinToString("; ") { (pair, why) -> "$pair ($why)" }
        val more = if (skipped.size > maxShown) " (+${skipped.size - maxShown} more)" else ""
        return "$head Not tested: $shown$more."
    }
}

object ForexLabCoverage {
    /** [skipReasons] holds the last reason a pair was skipped; a selected pair with no result and no reason got no candles. */
    fun build(selected: List<String>, testedSymbols: Collection<String>, skipReasons: Map<String, String>): ForexCoverage {
        val pairs = selected.distinct()
        val tested = pairs.filter { it in testedSymbols }
        val skipped = LinkedHashMap<String, String>()
        for (pair in pairs) if (pair !in testedSymbols) skipped[pair] = skipReasons[pair] ?: "no candles received"
        return ForexCoverage(pairs, tested, skipped)
    }
}
