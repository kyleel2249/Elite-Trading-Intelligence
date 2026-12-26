package com.scalper.bot.trading
/** Existing Day Trading bot ownership for the Forex H4/H1/M5 strategy. */
object ForexStrategyAssignments {
    const val STRATEGY_ID = "FOREX:MTF_BREAK_RETEST"
    const val EXECUTION_OWNER = "execution_agent"
    data class Assignment(val botId: String, val name: String, val responsibility: String, val stage: String)
    val bots = listOf(
        Assignment("day_atlas", "Atlas", "H4 directional bias; completed H4 structure and EMA20/EMA50 alignment", "H4_TREND"),
        Assignment("day_vega", "Vega", "H4 support/resistance zones and liquidity integrity", "H4_ZONES"),
        Assignment("day_vector", "Vector", "H1 close-confirmed structural break, M5 retest/rejection and signal ownership", "H1_BREAK_M5_ENTRY"),
        Assignment("day_lyra", "Lyra", "London/New York session suitability and retest freshness", "SESSION_RETEST"),
        Assignment("day_sage", "Sage", "Independent regime, macro/event context and validation veto", "CONTEXT_VALIDATION")
    )
    fun assignedBotIds(): Set<String> = bots.map { it.botId }.toSet()
    /** Only the canonical Bitget perpetual is an executable strategy instrument. */
    fun isDedicatedPair(symbol: String): Boolean = symbol.trim().uppercase() == GbpUsdStrategyLock.PERPETUAL
    fun supports(symbol: String): Boolean = isDedicatedPair(symbol)
}
