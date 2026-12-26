package com.scalper.bot.engine

import com.scalper.bot.trading.DayTradingBotPersona

/** Single reference list of what every Day-trading agent, Scalping bot, Alpha agent and the Critic is responsible for. */
object Responsibilities {
    val day: Map<String, String> = linkedMapOf(
        "day_atlas" to "Higher-timeframe market structure and directional bias",
        "day_vega" to "Liquidity sweeps, inducement and liquidity targets",
        "day_vector" to "Breakouts, displacement and retest confirmation",
        "day_lyra" to "Session timing, opening ranges and institutional cycles",
        "day_sage" to "Fundamental context, regime assessment and independent validation"
    )

    val bots: Map<String, String> = linkedMapOf(
        "bot_nyx" to "Order-book imbalance and liquidity persistence",
        "bot_vega" to "Liquidity sweep and rejection",
        "bot_cipher" to "BOS, CHoCH, FVG and order-block structure",
        "bot_razor" to "Execution costs and spread veto",
        "bot_pulse" to "Relative volume and momentum expansion",
        "bot_wraith" to "RSI exhaustion and reversal context",
        "bot_vector" to "Breakout and retest entries",
        "bot_shade" to "VWAP deviation and mean reversion"
    )

    val agents: Map<String, String> = linkedMapOf(
        "agent_atlas" to "Independent higher-timeframe context",
        "agent_lyra" to "Session and opening-range context",
        "agent_kestrel" to "EMA and VWAP trend confirmation",
        "agent_morpheus" to "Momentum exhaustion",
        "agent_oracle" to "Economic calendar and event risk",
        "agent_titan" to "Risk and market-regime classification",
        "agent_solstice" to "Independent risk monitoring and emergency veto",
        "agent_meridian" to "Correlation and exposure analysis"
    )

    const val CRITIC_ID = "critic"
    const val CRITIC = "Strategy research, failure diagnosis and independent validation"

    val all: Map<String, String> = LinkedHashMap<String, String>().apply {
        putAll(day); putAll(bots); putAll(agents); put(CRITIC_ID, CRITIC)
    }

    fun forDay(p: DayTradingBotPersona): String = day.getValue(p.botId)
    fun forBot(p: ScalperBotPersona): String = bots.getValue("bot_" + p.name.lowercase(java.util.Locale.US))
    fun forAgent(p: AlphaAgentPersona): String = agents.getValue("agent_" + p.name.lowercase(java.util.Locale.US))
}
