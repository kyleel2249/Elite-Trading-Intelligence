package com.scalper.bot.trading

/** Department selection shape retained for compatibility; both departments are pinned to one contract. */
data class PairSelection(val scalping: List<String>, val day: List<String>) {
    val all: List<String> get() = (scalping + day).distinct()
}

/** Sigmael Auto Trade is a single-instrument Bitget perpetual system. */
object TradingUniverse {
    const val ONLY_SYMBOL = "GBPUSDUSDT"
    val defaultSymbols: List<String> = listOf(ONLY_SYMBOL)
    val defaultSelection = PairSelection(defaultSymbols, defaultSymbols)
    const val MAX_PER_DEPARTMENT = 1
    @Volatile var selection: PairSelection = defaultSelection
        private set
    val symbols: List<String> get() = defaultSymbols
    val label: String get() = "GBP/USD perpetual (GBPUSDUSDT)"
    fun canonical(symbol: String): String =
        com.scalper.bot.data.ForexMarketUniverse.contractCandidates(symbol).firstOrNull() ?: symbol.trim().uppercase()
    fun clean(@Suppress("UNUSED_PARAMETER") list: List<String>): List<String> = defaultSymbols
    fun select(@Suppress("UNUSED_PARAMETER") next: PairSelection) { selection = defaultSelection }
    fun allows(symbol: String): Boolean = canonical(symbol) == ONLY_SYMBOL
    fun rejection(symbol: String): String = "$symbol is not tradable. Sigmael Auto Trade supports only $ONLY_SYMBOL."
}
