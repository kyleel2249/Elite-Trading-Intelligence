package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VoteTrackRecordTest {
    private fun ballot(family: EvidenceFamily, agent: String, dir: Int, obs: String = agent) = AgentBallot(family, agent, dir, "$agent saw it", obs)
    private val gates = listOf(
        AgentBallot(EvidenceFamily.EXECUTION, "Execution", 0, "spread ok", gate = true),
        AgentBallot(EvidenceFamily.RISK_REGIME, "Risk", 0, "regime ok", gate = true)
    )

    /** [n] scored votes where [agent] voted long; [right] of them were followed by a rise. */
    private fun history(agent: String, family: EvidenceFamily, n: Int, right: Int) = List(n) { i ->
        VoteRecord(i.toLong(), "EURUSD.s", "15m", i.toLong(), 1.1, 1, false, "TEST", VoteOutcome.APPROVED, false, "",
            listOf(ballot(family, agent, 1)), movePct = if (i < right) 0.1 else -0.1)
    }

    private fun approvedTally(vararg ballots: AgentBallot): VoteTally = VoteCount.tally(1, ballots.toList() + gates)

    @Test fun accuracyUsesAPriorAndIgnoresNoise() {
        val book = VoteTrackRecord.records(history("Structure", EvidenceFamily.MARKET_STRUCTURE, 2, 2))
        val a = book.getValue("Structure")
        assertEquals(0.6, a.accuracy, 1e-9)   // (4+2)/(8+2): two right calls barely move it
        assertEquals(AgentStanding.UNPROVEN, a.standing)
        val noise = history("Structure", EvidenceFamily.MARKET_STRUCTURE, 5, 5).map { it.copy(movePct = 0.005) }
        assertTrue(VoteTrackRecord.records(noise).isEmpty())
    }

    @Test fun standingFollowsTheEvidence() {
        val good = VoteTrackRecord.records(history("Momentum", EvidenceFamily.MOMENTUM_VOLUME, 60, 45)).getValue("Momentum")
        assertEquals(AgentStanding.PROVEN, good.standing)
        assertTrue(good.weight in 1.0..2.0 && good.weight > 1.0)
        val bad = VoteTrackRecord.records(history("Liquidity", EvidenceFamily.LIQUIDITY, 60, 15)).getValue("Liquidity")
        assertEquals(AgentStanding.DISCREDITED, bad.standing)
        assertEquals(0.0, bad.weight, 0.0)
        assertTrue(bad.low <= bad.accuracy && bad.accuracy <= bad.high)
    }

    @Test fun withoutHistoryWeightingChangesNothing() {
        val tally = approvedTally(ballot(EvidenceFamily.MARKET_STRUCTURE, "Structure", 1), ballot(EvidenceFamily.MOMENTUM_VOLUME, "Momentum", 1))
        assertEquals(VoteOutcome.APPROVED, tally.outcome)
        assertEquals(VoteOutcome.APPROVED, VoteTrackRecord.apply(tally, 1, emptyList(), VoteWeighting.TRACK_RECORD).outcome)
        assertSame(tally, VoteTrackRecord.apply(tally, 1, history("Structure", EvidenceFamily.MARKET_STRUCTURE, 60, 0), VoteWeighting.COUNT))
    }

    @Test fun aDiscreditedSupporterNoLongerCountsTowardTheQuorum() {
        val tally = approvedTally(ballot(EvidenceFamily.MARKET_STRUCTURE, "Structure", 1), ballot(EvidenceFamily.LIQUIDITY, "Liquidity", 1))
        val out = VoteTrackRecord.apply(tally, 1, history("Liquidity", EvidenceFamily.LIQUIDITY, 60, 15), VoteWeighting.TRACK_RECORD)
        assertEquals(VoteOutcome.REJECTED, out.outcome)
        assertTrue(out.reason.contains("Liquidity"))
    }

    @Test fun aProvenOpponentCanOutweighUnprovenSupport() {
        val tally = approvedTally(
            ballot(EvidenceFamily.MARKET_STRUCTURE, "Structure", 1), ballot(EvidenceFamily.LIQUIDITY, "Liquidity", 1),
            ballot(EvidenceFamily.MOMENTUM_VOLUME, "Momentum", -1)
        )
        assertEquals(VoteOutcome.APPROVED, tally.outcome)   // 2 for, 1 against passes the count rule
        // Momentum proven (and voting short here) carries up to 2.0 against 1.0 + 1.0.
        val proven = history("Momentum", EvidenceFamily.MOMENTUM_VOLUME, 200, 180)
        val out = VoteTrackRecord.apply(tally, 1, proven, VoteWeighting.TRACK_RECORD)
        assertEquals(VoteOutcome.REJECTED, out.outcome)
        assertTrue(out.reason.contains("track-record weight"))
    }

    @Test fun weightingNeverApprovesARefusal() {
        val refused = approvedTally(ballot(EvidenceFamily.MARKET_STRUCTURE, "Structure", 1))
        assertEquals(VoteOutcome.REJECTED, refused.outcome)
        val proven = history("Structure", EvidenceFamily.MARKET_STRUCTURE, 200, 190)
        assertSame(refused, VoteTrackRecord.apply(refused, 1, proven, VoteWeighting.TRACK_RECORD))
    }
}
