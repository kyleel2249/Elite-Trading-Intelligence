package com.scalper.bot.agents

import com.scalper.bot.trading.SetupDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectionalGovernanceTest {
    private val long = SetupDirection.LONG
    private val short = SetupDirection.SHORT
    private val neutral = SetupDirection.NEUTRAL

    private fun picture(
        m5: SetupDirection = short, m15: SetupDirection = short, h1: SetupDirection = short,
        s5: SetupDirection = short, s15: SetupDirection = short, s1h: SetupDirection = short,
        amd: SetupDirection = neutral, score: Int = 70, known: Boolean = true
    ) = TimeframeReadings(
        TimeframeReading("5m", m5, score, known), TimeframeReading("15m", m15, score, known), TimeframeReading("1h", h1, score, known),
        StrategyReading("5m", s5, 70), StrategyReading("15m", s15, 70), StrategyReading("1h", s1h, 70), amd
    )

    private fun reconcile(side: String, r: TimeframeReadings, reversal: Boolean = false, minScore: Int = 50, minConfidence: Int = 50) =
        DirectionalGovernance.reconcile(side, r, reversal, minScore, minConfidence)

    @Test fun aSideEveryTimeframeApprovesIsAllowed() {
        val v = reconcile("SHORT", picture())
        assertTrue(v.blocking.toString(), v.allowed)
        assertTrue(v.countertrend.isEmpty())
    }

    @Test fun aLongAgainstBearishConsensusIsBlockedAndExplained() {
        val v = reconcile("LONG", picture())
        assertFalse(v.allowed)
        assertTrue(v.blocking.any { it.contains("5m candle intelligence is SHORT, not LONG") })
        assertTrue(v.blocking.any { it.contains("15m strategy consensus is SHORT, not LONG") })
        assertTrue(v.picture.contains("5m SHORT/70"))
    }

    @Test fun aHigherTimeframeThatOpposesIsNotSilentlyConvertedIntoTheOtherSide() {
        // 5m and 15m SHORT with the 1h opposing: neither side is approved.
        val mixed = picture(h1 = long)
        val short1h = reconcile("SHORT", mixed)
        assertFalse(short1h.allowed)
        assertTrue(short1h.blocking.any { it.contains("1h structure is LONG, opposing SHORT") })
        assertFalse(reconcile("LONG", mixed).allowed)
    }

    @Test fun aZeroIntelligenceScoreIsNeverApprovedEvenWithReversalEvidence() {
        val zero = picture(score = 0)
        assertTrue(reconcile("SHORT", zero).blocking.any { it.contains("0/100") })
        assertFalse(reconcile("LONG", zero, reversal = true).allowed)
    }

    @Test fun missingHistoryFailsClosedEvenForAReversal() {
        assertFalse(reconcile("SHORT", picture(known = false)).allowed)
        assertFalse(reconcile("SHORT", TimeframeReadings.unavailable(), reversal = true).allowed)
    }

    @Test fun aCompleteReversalMayOpposeTheConsensusAndIsRecorded() {
        val v = reconcile("LONG", picture(), reversal = true)
        assertTrue(v.blocking.toString(), v.allowed)
        assertTrue(v.countertrend.isNotEmpty())
    }

    @Test fun aSessionDistributionAgainstTheSideBlocks() {
        assertFalse(reconcile("SHORT", picture(amd = long)).allowed)
        assertTrue(reconcile("SHORT", picture(amd = short)).allowed)
    }

    @Test fun aScoreBelowTheFloorIsAShortfallNotAnIntegrityFailure() {
        val v = reconcile("SHORT", picture(score = 40))
        assertTrue(v.allowed)
        assertEquals(2, v.shortfalls.size)
    }

    @Test fun aNeutralHigherTimeframeDoesNotInventADirection() {
        assertTrue(reconcile("SHORT", picture(h1 = neutral, s1h = neutral)).allowed)
    }

    @Test fun continuationOutranksFadingTheTrend() {
        val shortTrend = DirectionalGovernance.priority("SHORT", "trend", short, Regime.TRENDING_DOWN)
        val longMeanRev = DirectionalGovernance.priority("LONG", "meanrev", short, Regime.TRENDING_DOWN)
        assertTrue(shortTrend > longMeanRev)
        assertTrue(DirectionalGovernance.priority("LONG", "trend", null, Regime.TRENDING_DOWN) < 0)
        assertEquals(0, DirectionalGovernance.priority("LONG", "trend", neutral, Regime.RANGING))
    }

    private data class Candidate(val id: String, val side: String, val family: String, val score: Double)

    @Test fun aShortSignalIsNotStarvedByAnEarlierLongSignal() {
        val candidates = listOf(
            Candidate("MREV-LONG", "LONG", "meanrev", 1.9),
            Candidate("TREND-LONG", "LONG", "trend", 1.6),
            Candidate("TREND-SHORT", "SHORT", "trend", 1.3),
            Candidate("MOM-SHORT", "SHORT", "momentum", 1.2)
        )
        val ranked = DirectionalGovernance.rank(candidates, { it.side }, { it.family }, { it.score }, short, Regime.TRENDING_DOWN)
        assertEquals(listOf("TREND-SHORT", "MOM-SHORT", "TREND-LONG", "MREV-LONG"), ranked.map { it.id })
    }

    @Test fun candidatesWithEqualPriorityKeepScoreOrder() {
        val candidates = listOf(Candidate("A", "LONG", "trend", 1.1), Candidate("B", "LONG", "trend", 1.7))
        val ranked = DirectionalGovernance.rank(candidates, { it.side }, { it.family }, { it.score }, null, Regime.RANGING)
        assertEquals(listOf("B", "A"), ranked.map { it.id })
    }

    @Test fun theOrderSideMustBeTheApprovedSideAndMustNotOpposeTheConsensus() {
        assertNull(DirectionalGovernance.consistencyRefusal("SHORT", "SHORT", short, false))
        assertNotNull(DirectionalGovernance.consistencyRefusal("SHORT", "LONG", short, false))
        assertNotNull(DirectionalGovernance.consistencyRefusal("SHORT", null, short, false))
        assertNotNull(DirectionalGovernance.consistencyRefusal("LONG", "LONG", short, false))
        assertNull(DirectionalGovernance.consistencyRefusal("LONG", "LONG", short, true))
        assertNull(DirectionalGovernance.consistencyRefusal("LONG", "LONG", neutral, false))
        assertNull(DirectionalGovernance.consistencyRefusal("LONG", "LONG", null, false))
    }
}
