package com.sigmael.bot.domain

enum class CouncilStatus { READY, INSUFFICIENT_VOTES, NO_CONSENSUS, RISK_VETO }

data class CouncilDecision(
    val status: CouncilStatus,
    val direction: StrategySignal,
    val confidence: Double,
    val acceptedAgents: Int,
    val rejectedAgents: Int,
    val rationale: String,
    val executionEligible: Boolean = false
)

/**
 * Deterministic local consensus over already-produced agent votes.
 * This does not invoke agents, fetch private data, authorize accounts or place orders.
 */
object AgentCouncilEngine {
    fun evaluate(
        votes: List<AgentVote>,
        nowMillis: Long,
        maxAgeMillis: Long = 5 * 60_000L,
        minimumAgents: Int = 3,
        minimumConfidence: Double = 0.60
    ): CouncilDecision {
        require(maxAgeMillis > 0L && minimumAgents > 0)
        require(minimumConfidence.isFinite() && minimumConfidence in 0.0..1.0)
        val unique = votes.filter { it.agentId.isNotBlank() }
            .groupBy { it.agentId }.values.map { group -> group.maxBy { it.createdAtMillis } }
        val fresh = unique.filter {
            it.hasValidConfidence() && it.createdAtMillis <= nowMillis &&
                nowMillis - it.createdAtMillis <= maxAgeMillis
        }
        val rejected = votes.size - fresh.size
        if (fresh.any { it.veto }) {
            return CouncilDecision(CouncilStatus.RISK_VETO, StrategySignal.FLAT, 0.0,
                fresh.size, rejected, "A fresh agent vote explicitly raised a risk veto.")
        }
        if (fresh.size < minimumAgents) {
            return CouncilDecision(CouncilStatus.INSUFFICIENT_VOTES, StrategySignal.FLAT, 0.0,
                fresh.size, rejected, "Not enough distinct, fresh, valid agent votes.")
        }
        val longWeight = fresh.filter { it.direction == TradeDirection.LONG }.sumOf { it.confidence }
        val shortWeight = fresh.filter { it.direction == TradeDirection.SHORT }.sumOf { it.confidence }
        val total = longWeight + shortWeight
        if (total <= 0.0) {
            return CouncilDecision(CouncilStatus.NO_CONSENSUS, StrategySignal.FLAT, 0.0,
                fresh.size, rejected, "No directional votes were submitted.")
        }
        val direction = if (longWeight > shortWeight) StrategySignal.LONG
            else if (shortWeight > longWeight) StrategySignal.SHORT else StrategySignal.FLAT
        val confidence = maxOf(longWeight, shortWeight) / total
        val ready = direction != StrategySignal.FLAT && confidence >= minimumConfidence
        return CouncilDecision(
            if (ready) CouncilStatus.READY else CouncilStatus.NO_CONSENSUS,
            if (ready) direction else StrategySignal.FLAT,
            confidence, fresh.size, rejected,
            if (ready) "Distinct fresh votes meet the configured directional consensus threshold."
            else "Directional votes are tied or below the configured consensus threshold."
        )
    }
}
