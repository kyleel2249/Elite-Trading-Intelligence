package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiTimeframeIntelligenceGateTest {
    private fun result(
        direction: SetupDirection,
        score: Int = 75,
        regime: MarketRegime = MarketRegime.TRENDING_UP
    ) = IntelligenceResult(
        regime = regime,
        direction = direction,
        score = score,
        reasons = emptyList(),
        bullishFvg = null,
        bearishFvg = null,
        bullishSweep = false,
        bearishSweep = false,
        bullishBreakOfStructure = false,
        bearishBreakOfStructure = false,
        atrPercent = 0.5,
        volumeRatio = 1.2
    )

    @Test fun alignedTimeframesApproveDirectionalSetup() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.LONG), result(SetupDirection.LONG),
            result(SetupDirection.NEUTRAL, regime = MarketRegime.RANGING), 65
        )
        assertTrue(decision.allowed)
        assertEquals(SetupDirection.LONG, decision.direction)
    }

    @Test fun intermediateTimeframeConflictBlocksEntry() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.LONG), result(SetupDirection.SHORT),
            result(SetupDirection.NEUTRAL), 65
        )
        assertFalse(decision.allowed)
        assertEquals(SetupDirection.NEUTRAL, decision.direction)
    }

    @Test fun insufficientHigherTimeframeDataFailsClosed() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.SHORT, 75), result(SetupDirection.SHORT, 70),
            result(SetupDirection.NEUTRAL, 0, MarketRegime.INSUFFICIENT_DATA), 40
        )
        assertFalse(decision.allowed)
    }

    @Test fun higherTimeframeConflictBlocksEntry() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.LONG), result(SetupDirection.LONG),
            result(SetupDirection.SHORT), 65
        )
        assertFalse(decision.allowed)
    }

    @Test fun weakLiveScoreBlocksEntry() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.LONG, 64), result(SetupDirection.LONG, 80),
            result(SetupDirection.NEUTRAL), 65
        )
        assertFalse(decision.allowed)
    }

    @Test fun missingFastTimeframeHistoryBlocksEntry() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.LONG, regime = MarketRegime.INSUFFICIENT_DATA),
            result(SetupDirection.LONG), result(SetupDirection.NEUTRAL), 55
        )
        assertFalse(decision.allowed)
    }

    @Test fun higherTimeframeHighVolatilityDoesNotAutomaticallyBlockEntry() {
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(SetupDirection.LONG), result(SetupDirection.LONG),
            result(SetupDirection.LONG, regime = MarketRegime.HIGH_VOLATILITY), 55
        )
        assertTrue(decision.allowed)
        assertEquals(SetupDirection.LONG, decision.direction)
    }
}
