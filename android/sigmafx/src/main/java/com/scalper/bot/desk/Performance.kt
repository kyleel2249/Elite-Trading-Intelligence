package com.scalper.bot.desk

import kotlin.math.max
import kotlin.math.sqrt

/** Where an outcome came from. Only SHADOW and LIVE trades are verified results; a sealed backtest is shown but never ranked. */
enum class OutcomeSource(val verified: Boolean) {
    SEALED_TEST(false),
    SHADOW(true),
    LIVE(true)
}

/** One closed trade (or simulated trade) attributed to one agent, as a net percentage after costs. */
data class Outcome(
    val agentId: String,
    val atMs: Long,
    val pct: Double,
    val exitReason: String,
    val regime: MarketRegime,
    val source: OutcomeSource
)

data class AgentPerformance(
    val agentId: String,
    val trades: Int,
    val wins: Int,
    val winRatePct: Double,
    /** Null until there is at least one losing trade. */
    val profitFactor: Double?,
    val netPct: Double,
    val maxDrawdownPct: Double,
    val expectancyPct: Double,
    /** Mean over standard error: how many standard errors the average trade is above zero. Needs 2+ trades. */
    val tStat: Double,
    val consecutiveLosses: Int
)

data class RankedAgent(val rank: Int?, val agent: DeskAgent, val performance: AgentPerformance)

data class DepartmentPerformance(
    val department: Department,
    val agents: Int,
    val active: Int,
    val suspended: Int,
    val verifiedTrades: Int,
    val winRatePct: Double,
    val profitFactor: Double?,
    val netPct: Double,
    val bestAgentId: String?
)

object Performance {
    fun fromPcts(agentId: String, pcts: List<Double>): AgentPerformance {
        val n = pcts.size
        val wins = pcts.count { it > 0.0 }
        val grossProfit = pcts.filter { it > 0.0 }.sum()
        val grossLoss = -pcts.filter { it < 0.0 }.sum()
        var cumulative = 0.0
        var peak = 0.0
        var drawdown = 0.0
        for (x in pcts) {
            cumulative += x
            peak = max(peak, cumulative)
            drawdown = max(drawdown, peak - cumulative)
        }
        val mean = if (n == 0) 0.0 else pcts.sum() / n
        var tStat = 0.0
        if (n >= 2) {
            val variance = pcts.sumOf { (it - mean) * (it - mean) } / (n - 1)
            val sd = sqrt(variance)
            if (sd > 0.0) tStat = mean / (sd / sqrt(n.toDouble()))
        }
        var streak = 0
        for (x in pcts.asReversed()) {
            if (x < 0.0) streak++ else break
        }
        return AgentPerformance(
            agentId, n, wins, if (n == 0) 0.0 else wins * 100.0 / n,
            if (grossLoss > 0.0) grossProfit / grossLoss else null,
            pcts.sum(), drawdown, mean, tStat, streak
        )
    }

    /** Performance of one agent over the given outcomes (chronological by time). */
    fun of(agentId: String, outcomes: List<Outcome>): AgentPerformance =
        fromPcts(agentId, outcomes.filter { it.agentId == agentId }.sortedBy { it.atMs }.map { it.pct })

    /**
     * Agents compete on verified results only. An agent needs [minTrades] verified trades to be ranked; the rest are listed
     * unranked so a lucky first few trades cannot top the table.
     */
    fun leaderboard(agents: List<DeskAgent>, outcomes: List<Outcome>, minTrades: Int = 20): List<RankedAgent> {
        val verified = outcomes.filter { it.source.verified }
        val rows = agents.map { it to of(it.id, verified) }
        val ranked = rows.filter { it.second.trades >= minTrades }.sortedByDescending { it.second.tStat }
        val unranked = rows.filter { it.second.trades < minTrades }.sortedByDescending { it.second.trades }
        return ranked.mapIndexed { index, (agent, perf) -> RankedAgent(index + 1, agent, perf) } +
            unranked.map { (agent, perf) -> RankedAgent(null, agent, perf) }
    }

    fun departments(agents: List<DeskAgent>, outcomes: List<Outcome>): List<DepartmentPerformance> {
        val verified = outcomes.filter { it.source.verified }
        return Department.values().map { dept ->
            val members = agents.filter { it.style.department == dept }
            val ids = members.map { it.id }.toSet()
            val pooled = verified.filter { it.agentId in ids }.sortedBy { it.atMs }.map { it.pct }
            val perf = fromPcts(dept.name, pooled)
            val best = members.map { it to of(it.id, verified) }.filter { it.second.trades > 0 }.maxByOrNull { it.second.tStat }?.first?.id
            DepartmentPerformance(
                dept, members.size, members.count { it.status == AgentStatus.ACTIVE },
                members.count { it.status == AgentStatus.SUSPENDED },
                perf.trades, perf.winRatePct, perf.profitFactor, perf.netPct, best
            )
        }
    }
}
