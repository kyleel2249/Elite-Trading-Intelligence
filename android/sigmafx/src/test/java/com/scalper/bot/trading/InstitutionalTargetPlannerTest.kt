package com.scalper.bot.trading

import org.junit.Assert.*
import org.junit.Test

class InstitutionalTargetPlannerTest {
    private fun candles(low: Double = 99.6, high: Double = 100.4): List<MarketCandle> =
        (0 until 120).map { i ->
            MarketCandle(i * 300_000L, 100.0, high, low, 100.1, 100.0 + (i % 5) * 10.0)
        }

    private fun auction(levels: Map<AuctionIndicatorId, Double> = mapOf(
        AuctionIndicatorId.VOLUME_PROFILE_POC to 101.0,
        AuctionIndicatorId.VOLUME_PROFILE_VAH to 102.0,
        AuctionIndicatorId.VOLUME_PROFILE_VAL to 98.0,
        AuctionIndicatorId.HVN_NEAREST to 103.0,
        AuctionIndicatorId.LVN_NEAREST to 97.0,
        AuctionIndicatorId.PRIOR_DAY_HIGH to 104.0,
        AuctionIndicatorId.PRIOR_DAY_LOW to 96.0
    )) = AuctionMarketSnapshot(levels, emptyList(), "test profile", emptyList())

    @Test fun longTargetsNearestValidOpposingPocAndUsesSwingStop() {
        val result = InstitutionalTargetPlanner.plan(candles(), auction(), SetupDirection.LONG, 100.0)
        val plan = result.plan!!
        assertEquals(101.0, plan.targetPrice, 1e-9)
        assertTrue(plan.stopPrice < 100.0)
        assertEquals("POC", plan.targetSource)
        assertTrue(plan.rewardRisk >= 1.5)
        assertTrue(plan.slPercent <= 2.0)
    }

    @Test fun shortTargetsNearestValidOpposingValueLevel() {
        val result = InstitutionalTargetPlanner.plan(candles(), auction(), SetupDirection.SHORT, 100.0)
        val plan = result.plan!!
        assertEquals(98.0, plan.targetPrice, 1e-9)
        assertTrue(plan.stopPrice > 100.0)
        assertEquals("VAL", plan.targetSource)
        assertTrue(plan.rewardRisk >= 1.5)
    }

    @Test fun refusesPlanWhenStructuralStopExceedsRiskCap() {
        val result = InstitutionalTargetPlanner.plan(candles(low = 96.0), auction(), SetupDirection.LONG, 100.0)
        assertNull(result.plan)
        assertTrue(result.reason.contains("risk cap"))
    }

    @Test fun refusesPlanWhenNoOpposingLevelMeetsMinimumRewardToRisk() {
        val levels = mapOf(
            AuctionIndicatorId.VOLUME_PROFILE_POC to 99.9,
            AuctionIndicatorId.VOLUME_PROFILE_VAH to 99.8,
            AuctionIndicatorId.VOLUME_PROFILE_VAL to 98.0,
            AuctionIndicatorId.HVN_NEAREST to 99.7,
            AuctionIndicatorId.LVN_NEAREST to 97.0,
            AuctionIndicatorId.PRIOR_DAY_HIGH to 99.6,
            AuctionIndicatorId.PRIOR_DAY_LOW to 96.0
        )
        val result = InstitutionalTargetPlanner.plan(candles(), auction(levels), SetupDirection.LONG, 100.0)
        assertNull(result.plan)
        assertTrue(result.reason.contains("at least"))
    }

    @Test fun refusesInvalidHistoryAndNeutralDirection() {
        assertNull(InstitutionalTargetPlanner.plan(candles().take(20), auction(), SetupDirection.LONG, 100.0).plan)
        assertNull(InstitutionalTargetPlanner.plan(candles(), auction(), SetupDirection.NEUTRAL, 100.0).plan)
    }
}
