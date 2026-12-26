package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FxRetestCfdPlanTest {
    private fun signal(dir: Int, entry: Double, stop: Double, target: Double) =
        RetestSignal(dir, entry, stop, target, 1.0, RetestZone(entry - 0.5, entry), 0L, 0L)

    @Test fun agentIdIgnoresTheAccountSuffix() {
        assertEquals("fx-gbpusd", FxRetestCfdPlan.agentId("GBPUSD.s"))
        assertEquals("fx-gbpusd", FxRetestCfdPlan.agentId("GBPUSD.pro"))
        assertEquals("fx-gbpusd", FxRetestCfdPlan.agentId("GBPUSD"))
    }

    @Test fun namedPairsNotYetSelectedAreReported() {
        assertEquals(listOf("GBPUSD"), FxRetestCfdPlan.NAMED_PAIRS)
        assertEquals(listOf("GBPUSD"), FxRetestCfdPlan.missingNamed(listOf("EURUSD.s")))
        assertTrue(FxRetestCfdPlan.missingNamed(FxRetestCfdPlan.NAMED_PAIRS).isEmpty())
        assertTrue(FxRetestCfdPlan.missingNamed(emptyList()) { it == "EURJPY" }.isEmpty())
    }

    @Test fun batchTakesTheLeastRecentlyScannedDuePairs() {
        val last = mapOf("A" to 1_000L, "C" to 5_000L)
        assertEquals(listOf("B", "A"), FxRetestCfdPlan.pickBatch(listOf("A", "B", "C"), last, 70_000L, 60_000L, 2))
        assertEquals(listOf("B", "A"), FxRetestCfdPlan.pickBatch(listOf("A", "B", "C"), last + ("C" to 20_000L), 70_000L, 60_000L, 5))
    }

    @Test fun longExitsAreMeasuredFromTheLivePrice() {
        val plan = FxRetestCfdPlan.plan(signal(1, 100.0, 99.0, 102.0), 100.1)
        assertNull(plan.refusal)
        val exits = plan.exits!!
        assertEquals(1.0989, exits.slPercent, 1e-3)
        assertEquals(1.8981, exits.tpPercent, 1e-3)
    }

    @Test fun shortExitsMirrorLong() {
        val plan = FxRetestCfdPlan.plan(signal(-1, 100.0, 101.0, 98.0), 99.9)
        assertNull(plan.refusal)
        assertNotNull(plan.exits)
        assertTrue(plan.exits!!.tpPercent > plan.exits!!.slPercent * FxRetestCfdPlan.MIN_REWARD_RISK)
    }

    @Test fun boundedDriftIsAllowedWhenTheRemainingRewardStillMeetsTheRRFloor() {
        val plan = FxRetestCfdPlan.plan(signal(1, 100.0, 99.0, 102.0), 100.15)
        assertNull(plan.refusal)
        assertNotNull(plan.exits)
        assertTrue(plan.exits!!.tpPercent >= plan.exits!!.slPercent * FxRetestCfdPlan.MIN_REWARD_RISK)
    }

    @Test fun aChasedEntryBeyondHalfAnAtrIsRefused() {
        val plan = FxRetestCfdPlan.plan(signal(1, 100.0, 99.0, 102.0), 100.75)
        assertNull(plan.exits)
        assertTrue(plan.refusal!!.contains("moved"))
    }

    @Test fun smallRemainingRewardIsRefused() {
        val plan = FxRetestCfdPlan.plan(signal(1, 100.0, 99.0, 100.5), 100.0)
        assertNull(plan.exits)
        assertTrue(plan.refusal!!.contains("reward"))
    }

    @Test fun noPriceMeansNoOrder() {
        assertNull(FxRetestCfdPlan.plan(signal(1, 100.0, 99.0, 102.0), Double.NaN).exits)
    }
}
