package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** How a tally uses each agent's scored history. */
enum class VoteWeighting(val label: String) {
    /** Every independent observation counts once (the original rule). */
    COUNT("Count observations"),
    /** The original rule, then also weighted by each agent's track record. Can only refuse more, never approve more. */
    TRACK_RECORD("Also weigh track record");
}

enum class AgentStanding(val label: String) { UNPROVEN("unproven"), PROVEN("proven"), DISCREDITED("discredited") }

/**
 * One agent's scored calls and what they say about it. Accuracy is estimated with a Beta(4, 4) prior, so a few lucky or
 * unlucky calls barely move it; [chanceBetterThanCoin] is the posterior probability that the agent is right more often than
 * not. Only moves larger than [VoteTrackRecord.MIN_MOVE_PCT] are scored, so noise does not count as being right.
 */
data class AgentRecord(val agent: String, val right: Int, val scored: Int) {
    private val a get() = VoteTrackRecord.PRIOR + right
    private val b get() = VoteTrackRecord.PRIOR + (scored - right)
    val accuracy: Double get() = a / (a + b)
    private val sd: Double get() = sqrt(a * b / ((a + b) * (a + b) * (a + b + 1)))
    /** 90% credible range for the accuracy (normal approximation to the Beta posterior). */
    val low: Double get() = (accuracy - 1.645 * sd).coerceIn(0.0, 1.0)
    val high: Double get() = (accuracy + 1.645 * sd).coerceIn(0.0, 1.0)
    val chanceBetterThanCoin: Double get() = BacktestEvidence.normalCdf((accuracy - 0.5) / sd)
    val standing: AgentStanding get() = when {
        scored < VoteTrackRecord.MIN_SCORED -> AgentStanding.UNPROVEN
        chanceBetterThanCoin >= 0.9 -> AgentStanding.PROVEN
        chanceBetterThanCoin <= 0.1 -> AgentStanding.DISCREDITED
        else -> AgentStanding.UNPROVEN
    }
    /**
     * Vote weight: 1 for an agent without a verdict, rising with proven skill (log-odds of its accuracy) up to 2, and 0
     * for a discredited agent.
     */
    val weight: Double get() = when (standing) {
        AgentStanding.DISCREDITED -> 0.0
        AgentStanding.UNPROVEN -> 1.0
        AgentStanding.PROVEN -> (1.0 + ln(accuracy / (1 - accuracy))).coerceIn(1.0, 2.0)
    }
}

/**
 * Track-record weighting for the independent agent vote. Pure Kotlin and deterministic.
 *
 * The original count rule always applies first. With [VoteWeighting.TRACK_RECORD] the vote must also pass two checks that
 * use the scored history: support from discredited agents does not count toward the quorum, and the weighted support must
 * outweigh the weighted opposition. So weighting can turn an approval into a refusal, never the reverse, and with no
 * scored history it changes nothing.
 */
object VoteTrackRecord {
    const val PRIOR = 4.0
    const val MIN_SCORED = 20
    /** Smaller moves over the scoring horizon are treated as noise and not scored. */
    const val MIN_MOVE_PCT = 0.02

    fun records(history: List<VoteRecord>, minMovePct: Double = MIN_MOVE_PCT): Map<String, AgentRecord> {
        val tally = sortedMapOf<String, Pair<Int, Int>>()
        for (r in history) {
            val move = r.movePct ?: continue
            if (abs(move) < minMovePct) continue
            for (b in r.ballots) {
                if (!b.family.directional || b.direction == 0) continue
                val (right, total) = tally[b.agent] ?: (0 to 0)
                tally[b.agent] = (right + if (move * b.direction > 0) 1 else 0) to (total + 1)
            }
        }
        return tally.mapValues { (agent, v) -> AgentRecord(agent, v.first, v.second) }
    }

    /** Applies [weighting] to a count-rule [tally] for [side]. Returns the tally unchanged unless it must become a refusal. */
    fun apply(tally: VoteTally, side: Int, history: List<VoteRecord>, weighting: VoteWeighting): VoteTally {
        if (weighting == VoteWeighting.COUNT || tally.outcome != VoteOutcome.APPROVED || side == 0) return tally
        val book = records(history)
        fun weight(agent: String) = book[agent]?.weight ?: 1.0
        val directional = tally.ballots.filter { it.family.directional && it.direction != 0 && it.evidence.isNotBlank() }
        // Same grouping as the count rule: one observation is one vote, read both ways it is none.
        val observations = directional.groupBy { it.observation.ifBlank { it.agent } }.values.mapNotNull { votes ->
            val dir = votes.map { it.direction }.distinct().singleOrNull() ?: return@mapNotNull null
            Triple(dir, votes.maxOf { weight(it.agent) }, votes.map { it.agent })
        }
        val credible = observations.count { it.first == side && it.second > 0.0 }
        val forWeight = observations.filter { it.first == side }.sumOf { it.second }
        val againstWeight = observations.filter { it.first == -side }.sumOf { it.second }
        val problems = ArrayList<String>()
        val discounted = observations.filter { it.first == side && it.second == 0.0 }.flatMap { it.third }
        if (credible < ApprovalStandard.MIN_DIRECTIONAL_FAMILIES)
            problems += "only $credible credible supporting observation(s) once discredited agents (${discounted.joinToString()}) are discounted"
        if (forWeight <= againstWeight)
            problems += String.format(java.util.Locale.US, "track-record weight %.2f for against %.2f opposed", forWeight, againstWeight)
        if (problems.isEmpty()) return tally.copy(reason = tally.reason + String.format(java.util.Locale.US, "; track-record weight %.2f for, %.2f against", forWeight, againstWeight))
        return tally.copy(outcome = VoteOutcome.REJECTED, reason = tally.reason + "; refused on track record: " + problems.joinToString("; "))
    }
}
