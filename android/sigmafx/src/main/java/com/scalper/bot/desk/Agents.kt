package com.scalper.bot.desk

import com.scalper.bot.strategy.Series
import kotlin.math.max
import kotlin.math.sqrt

/** Builds the signal function of an agent, including ensembles (an agent plus a confirming partner style). */
object AgentSignals {
    /** A partner confirms if it signalled the same direction on any of the last few bars. */
    const val CONFIRM_BARS = 3

    /** Regime-specific parameters when the lab found some that held up out of sample, otherwise the agent's general ones. */
    fun paramsFor(agent: DeskAgent, regime: MarketRegime): StyleParams? = agent.regimeParams[regime] ?: agent.params

    fun build(style: AgentStyle, partner: AgentStyle?, s: Series, params: StyleParams, partnerParams: StyleParams?): (Int) -> Int {
        val primary = StyleSignals.build(style, s, params)
        if (partner == null || partnerParams == null) return primary
        val confirm = StyleSignals.build(partner, s, partnerParams)
        return { i ->
            val d = primary(i)
            if (d == 0) 0 else {
                var agreed = false
                for (j in max(0, i - CONFIRM_BARS)..i) if (confirm(j) == d) { agreed = true; break }
                if (agreed) d else 0
            }
        }
    }

    fun build(agent: DeskAgent, s: Series, params: StyleParams): (Int) -> Int =
        build(agent.style, agent.partner, s, params, agent.partnerParams)
}

/**
 * Agents often fire on the same move, and several votes for one move are not independent evidence. Each voter's weight is divided
 * by one plus the summed positive correlation (of recent signal histories) with the other voters.
 */
object Correlation {
    fun pearson(a: IntArray, b: IntArray): Double {
        val n = minOf(a.size, b.size)
        if (n < 2) return 0.0
        var ma = 0.0
        var mb = 0.0
        for (i in 0 until n) { ma += a[i]; mb += b[i] }
        ma /= n; mb /= n
        var cov = 0.0
        var va = 0.0
        var vb = 0.0
        for (i in 0 until n) {
            val x = a[i] - ma
            val y = b[i] - mb
            cov += x * y; va += x * x; vb += y * y
        }
        return if (va <= 0.0 || vb <= 0.0) 0.0 else cov / sqrt(va * vb)
    }

    /** Independence factor in (0, 1] per agent id: 1.0 is a vote that no other voter echoes. */
    fun independence(histories: Map<String, IntArray>): Map<String, Double> {
        val ids = histories.keys.toList()
        return ids.associateWith { id ->
            var echo = 0.0
            for (other in ids) if (other != id) echo += max(0.0, pearson(histories.getValue(id), histories.getValue(other)))
            1.0 / (1.0 + echo)
        }
    }
}

/**
 * Capital weight of an agent for live sizing, 0 to 1. Only ACTIVE agents (verified on shadow trades) carry any. The weight rises with
 * the t-statistic of verified trades and falls with drawdown; it is a share of the configured size, never an increase over it.
 */
object Allocation {
    fun weight(agent: DeskAgent, perf: AgentPerformance): Double {
        if (agent.status != AgentStatus.ACTIVE) return 0.0
        val edge = (0.25 + 0.25 * perf.tStat.coerceAtLeast(0.0)).coerceIn(0.25, 1.0)
        val drawdownCut = 1.0 - (perf.maxDrawdownPct / 20.0).coerceIn(0.0, 0.5)
        return (edge * drawdownCut).coerceIn(0.1, 1.0)
    }
}

/** What the desk says about one live trade idea. It can only resize a trade; it never blocks one and never replaces the risk gate. */
data class DeskVote(
    val direction: Int,
    val agreement: Double,
    val voters: Int,
    /** Multiplies the planned trade size. Always within [MIN_FACTOR, MAX_FACTOR]. */
    val sizeFactor: Double,
    val note: String
)

object DeskAdvisor {
    const val MAX_FACTOR = 1.15
    const val MIN_FACTOR = 0.6
    private const val UP = 0.15
    private const val DOWN = 0.4

    val NEUTRAL = DeskVote(0, 0.0, 0, 1.0, "Desk has no verified opinion")

    /** [side] is +1 for a long idea and -1 for a short. [weights] are agent capital weights (see [Allocation]). */
    fun vote(side: Int, scan: DeskScan, weights: Map<String, Double>): DeskVote {
        val c = scan.overall
        if (side == 0 || c.direction == 0 || c.voters < 2) return NEUTRAL
        val backing = scan.signals.filter { it.mode == SignalMode.LIVE_ELIGIBLE && it.direction == c.direction }
        val mean = if (backing.isEmpty()) 0.0 else backing.sumOf { weights[it.agentId] ?: 0.0 } / backing.size
        val names = backing.joinToString(", ") { it.agentId }
        return if (c.direction == side) {
            val f = (1.0 + UP * mean).coerceIn(1.0, MAX_FACTOR)
            DeskVote(c.direction, c.agreement, c.voters, f, "Desk agrees (${pct(c.agreement)} of weight, ${c.voters} voters: $names)")
        } else {
            val f = (1.0 - DOWN * mean).coerceIn(MIN_FACTOR, 1.0)
            DeskVote(c.direction, c.agreement, c.voters, f, "Desk disagrees (${pct(c.agreement)} of weight, ${c.voters} voters: $names); size reduced, trade not blocked")
        }
    }

    private fun pct(d: Double) = String.format(java.util.Locale.US, "%.0f%%", d * 100.0)
}
