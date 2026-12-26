package com.scalper.bot.desk

import java.util.Locale

/**
 * UNPROVEN: never passed the lab. PROBATION: passed the lab, trades only as a shadow until it proves itself.
 * ACTIVE: verified and eligible for live consensus. SUSPENDED: deteriorated; investigated, then must re-qualify.
 */
enum class AgentStatus { UNPROVEN, PROBATION, ACTIVE, SUSPENDED }

data class RetirementPolicy(
    /** Number of most recent verified trades judged for deterioration. */
    val window: Int = 20,
    /** Trades needed inside the window before profit factor or drawdown is judged. */
    val minTrades: Int = 10,
    val minPf: Double = 0.8,
    val maxConsecutiveLosses: Int = 7,
    /** Largest peak-to-trough drop, in summed trade percent, tolerated inside the window. */
    val maxWindowDrawdownPct: Double = 8.0,
    val probationTrades: Int = 15,
    val probationMinPf: Double = 1.1
)

enum class ProbationVerdict { PENDING, PASS, FAIL }

data class FailureInvestigation(
    val agentId: String,
    val tradesReviewed: Int,
    val losses: Int,
    val lossShareByRegime: Map<MarketRegime, Double>,
    val lossShareByExit: Map<String, Double>,
    val worstRegime: MarketRegime?,
    val hypothesis: String,
    val recommendation: String
)

object Lifecycle {
    /** Reason to suspend an ACTIVE agent, or null. Only verified outcomes since the agent last changed status count. */
    fun review(agent: DeskAgent, verified: List<Outcome>, policy: RetirementPolicy): String? {
        val mine = verified.filter { it.agentId == agent.id && it.atMs >= agent.sinceMs }.sortedBy { it.atMs }
        val all = Performance.fromPcts(agent.id, mine.map { it.pct })
        if (all.consecutiveLosses >= policy.maxConsecutiveLosses) {
            return "${all.consecutiveLosses} consecutive losing trades (limit ${policy.maxConsecutiveLosses})"
        }
        if (mine.size >= policy.minTrades) {
            val recent = Performance.fromPcts(agent.id, mine.takeLast(policy.window).map { it.pct })
            val pf = recent.profitFactor
            if (pf != null && pf < policy.minPf) {
                return "Profit factor ${f(pf)} over the last ${recent.trades} trades is below ${f(policy.minPf)}"
            }
            if (recent.maxDrawdownPct > policy.maxWindowDrawdownPct) {
                return "Drawdown ${f(recent.maxDrawdownPct)}% over the last ${recent.trades} trades exceeds ${f(policy.maxWindowDrawdownPct)}%"
            }
        }
        return null
    }

    /** Works out where and how the recent losses happened, so the next research round knows what to fix. */
    fun investigate(agent: DeskAgent, outcomes: List<Outcome>, policy: RetirementPolicy): FailureInvestigation {
        val recent = outcomes.filter { it.agentId == agent.id }.sortedBy { it.atMs }.takeLast(policy.window)
        val losses = recent.filter { it.pct < 0.0 }
        if (losses.isEmpty()) {
            return FailureInvestigation(agent.id, recent.size, 0, emptyMap(), emptyMap(), null, "No losing trades in the review window", "No change needed")
        }
        val byRegime = losses.groupBy { it.regime }.mapValues { it.value.size.toDouble() / losses.size }
        val byExit = losses.groupBy { it.exitReason }.mapValues { it.value.size.toDouble() / losses.size }
        val worst = byRegime.maxByOrNull { it.value }?.key
        val mismatched = byRegime.filter { it.key !in agent.style.suited }.values.sum()
        val stopShare = byExit["SL"] ?: 0.0
        val timeShare = byExit["TIME"] ?: 0.0
        val hypothesis: String
        val recommendation: String
        when {
            mismatched >= 0.6 -> {
                hypothesis = "Regime mismatch: ${pct(mismatched)} of losses came in regimes this style is not built for"
                recommendation = "Re-research, and rely on the regime gate (worst regime ${worst ?: "n/a"})"
            }
            stopShare >= 0.7 -> {
                hypothesis = "Stop-outs: ${pct(stopShare)} of losses hit the stop, so entry timing or stop distance no longer fits current volatility"
                recommendation = "Re-research on fresh data with the full stop and target range"
            }
            timeShare >= 0.5 -> {
                hypothesis = "No follow-through: ${pct(timeShare)} of losses ended on the time limit"
                recommendation = "Re-research with shorter holding limits and stricter entry thresholds"
            }
            else -> {
                hypothesis = "No single cause stands out; treat as general edge decay"
                recommendation = "Re-research on fresh data and require the sealed test again"
            }
        }
        return FailureInvestigation(agent.id, recent.size, losses.size, byRegime, byExit, worst, hypothesis, recommendation)
    }

    /** Probation is judged on verified trades since the agent entered probation. */
    fun probation(agent: DeskAgent, verified: List<Outcome>, policy: RetirementPolicy): ProbationVerdict {
        val mine = verified.filter { it.agentId == agent.id && it.atMs >= agent.sinceMs }.sortedBy { it.atMs }
        val perf = Performance.fromPcts(agent.id, mine.map { it.pct })
        if (perf.consecutiveLosses >= policy.maxConsecutiveLosses) return ProbationVerdict.FAIL
        if (mine.size < policy.probationTrades) return ProbationVerdict.PENDING
        val pf = perf.profitFactor
        return if ((pf == null || pf >= policy.probationMinPf) && perf.netPct > 0.0) ProbationVerdict.PASS else ProbationVerdict.FAIL
    }

    private fun f(d: Double) = String.format(Locale.US, "%.2f", d)
    private fun pct(d: Double) = String.format(Locale.US, "%.0f%%", d * 100.0)
}
