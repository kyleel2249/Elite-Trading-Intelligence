package com.scalper.bot.trading

import com.scalper.bot.desk.intel.MultiTimeframeEngine
import com.scalper.bot.engine.AlphaAgentPersona
import com.scalper.bot.engine.ScalperBotPersona
import com.scalper.bot.desk.Ind
import com.scalper.bot.strategy.Series
import java.util.Locale

/** The day-trading version of one scalping bot or agent. [signal] is null when it does not trade, with [reason] saying why. */
data class DayStyleSignal(val direction: Int, val score: Int, val tpPercent: Double, val slPercent: Double, val barT: Long, val tags: List<String> = emptyList())

data class DayStyleCheck(
    val botId: String,
    val signal: DayStyleSignal?,
    val reason: String,
    /** True when a vote existed and a day rule refused it, false when the bot simply saw nothing. */
    val refused: Boolean = false,
    val conditions: List<Pair<String, Boolean>> = emptyList()
)

/**
 * The same persona vote the scalper casts, read on closed 15m candles and held to day-trading rules: a 1h trend that
 * agrees, a 4h trend that does not oppose, a stop sized from 15m volatility and a 2R target. Trades Live like every other bot. Pure Kotlin.
 */
object DayStyle {
    const val PREFIX = "DAYSTYLE:"
    const val MIN_SCORE = 65
    const val ATR_STOP = 1.5
    const val REWARD = 2.0
    const val MAX_OPEN = 4

    /** Every scalping bot and agent, id to display name. */
    val bots: List<Pair<String, String>> =
        ScalperBotPersona.values().map { "bot_" + it.name.lowercase(Locale.US) to "Bot " + it.name.lowercase(Locale.US).replaceFirstChar(Char::uppercase) } +
            AlphaAgentPersona.values().map { "agent_" + it.name.lowercase(Locale.US) to "Agent " + it.name.lowercase(Locale.US).replaceFirstChar(Char::uppercase) }

    /** The evidence family a persona's own vote belongs to. */
    private fun familyTag(f: StrategyFamily): String = when (f) {
        StrategyFamily.TREND_FOLLOWING -> "trend_vote"
        StrategyFamily.MOMENTUM, StrategyFamily.VOLATILITY_FILTER -> "momentum_vote"
        StrategyFamily.BREAKOUT -> "breakout_vote"
        StrategyFamily.MEAN_REVERSION -> "value_rejection_vote"
        StrategyFamily.SMART_MONEY_CONCEPTS -> "liquidity_sweep_vote"
    }

    fun owns(strategyId: String?): Boolean = strategyId?.startsWith(PREFIX) == true

    /** [s] holds closed 15m candles only. */
    fun evaluate(s: Series, enabled: Set<String>): List<DayStyleCheck> {
        if (enabled.isEmpty()) return emptyList()
        if (s.size < DayTradingStrategy.MIN_BARS) {
            return enabled.map { DayStyleCheck(it, null, "needs ${DayTradingStrategy.MIN_BARS} closed 15m candles, have ${s.size}") }
        }
        val bars = (maxOf(0, s.size - 250) until s.size).map { MarketCandle(s.t[it], s.o[it], s.h[it], s.l[it], s.c[it], s.v[it]) }
        val votes = PersonaStrategies.evaluate(bars).associateBy { it.strategyId }
        val last = s.size - 1
        val h1 = MultiTimeframeEngine.compute(s, DayTradingStrategy.H1)
        val h4 = MultiTimeframeEngine.compute(s, DayTradingStrategy.H4)
        val stop = ATR_STOP * Ind.atr(s, 14)[last] / s.c[last] * 100.0
        return enabled.map { id ->
            val vote = votes[id] ?: return@map DayStyleCheck(id, null, "no 15m vote available")
            val dir = when (vote.direction) {
                SetupDirection.LONG -> 1
                SetupDirection.SHORT -> -1
                SetupDirection.NEUTRAL -> return@map DayStyleCheck(id, null, "no direction on 15m: ${vote.explanation}")
            }
            val conditions = listOf(
                "Score at least $MIN_SCORE (${vote.score})" to (vote.score >= MIN_SCORE),
                "1h trend agrees" to (h1.ready && h1.trend[last] == dir),
                "4h trend does not oppose" to (h4.ready && h4.trend[last] != -dir),
                String.format(Locale.US, "1.5 ATR stop %.2f%% is at most %.2f%%", stop, DayTradingStrategy.MAX_SL) to
                    (stop.isFinite() && stop <= DayTradingStrategy.MAX_SL)
            )
            val failed = conditions.filter { !it.second }
            if (failed.isNotEmpty()) {
                DayStyleCheck(id, null, "day rules refused: " + failed.joinToString("; ") { it.first }, true, conditions)
            } else {
                val sl = maxOf(stop, DayTradingStrategy.MIN_SL)
                DayStyleCheck(id, DayStyleSignal(dir, vote.score, sl * REWARD, sl, s.t[last], listOf("htf_bias_1h_4h_agree", familyTag(vote.family))), vote.explanation, false, conditions)
            }
        }
    }
}

/** Results of one bot's day version, as net percentages of position size after estimated fees. */
data class DayStyleStats(val trades: Int, val wins: Int, val netPct: Double, val avgWinPct: Double, val avgLossPct: Double, val maxDrawdownPct: Double) {
    companion object {
        fun of(results: List<Double>): DayStyleStats {
            var total = 0.0
            var peak = 0.0
            var drawdown = 0.0
            for (r in results) {
                total += r
                peak = maxOf(peak, total)
                drawdown = maxOf(drawdown, peak - total)
            }
            val wins = results.filter { it > 0.0 }
            val losses = results.filter { it <= 0.0 }
            return DayStyleStats(results.size, wins.size, total, if (wins.isEmpty()) 0.0 else wins.average(),
                if (losses.isEmpty()) 0.0 else losses.average(), drawdown)
        }
    }
}
