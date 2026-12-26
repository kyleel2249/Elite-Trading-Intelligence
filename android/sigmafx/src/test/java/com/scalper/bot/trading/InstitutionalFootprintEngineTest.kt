package com.scalper.bot.trading

import org.junit.Assert.*
import org.junit.Test

class InstitutionalFootprintEngineTest {
    @Test fun missingOrStaleFootprintIsUnavailableAndNeverBlocks() {
        val result = InstitutionalFootprintEngine.evaluate(
            OrderFlowSnapshot(tape = null, depth = null, absorption = null, streaming = false)
        )
        assertEquals("unavailable", result.status)
        assertEquals(0, result.direction)
        assertTrue(result.advisoryOnly)
        assertFalse(result.mayBlockExecution)
        assertTrue(result.summary.contains("execution is unaffected"))
    }

    @Test fun alignedTapeAndDepthProduceBuyerSideAdvisory() {
        val tape = TapeReading(
            prints = 40, buyShare = 0.78, delta = 56.0, cvd = 90.0, cvdSlope = 0.56,
            priceChangePct = 0.01, cvd1m = 56.0, cvd5m = 90.0, cvd15m = 110.0,
            cvdSlope5m = 0.60, complete1m = true, complete5m = true,
            exchangeClassifiedShare = 0.95, largePrintDelta = 20.0
        )
        val depth = DepthFlowReading(
            updates = 20, ofiShort = 12.0, ofiLong = 30.0, ofiNormalized = 0.65,
            bidAddedUsd = 500.0, bidCancelledUsd = 50.0, askAddedUsd = 40.0,
            askCancelledUsd = 300.0, bidConsumedUsd = 200.0, askConsumedUsd = 100.0,
            windowMs = 60_000L
        )
        val result = InstitutionalFootprintEngine.evaluate(
            OrderFlowSnapshot(tape, depth, null, streaming = true)
        )
        assertEquals("available", result.status)
        assertEquals(1, result.direction)
        assertTrue(result.score >= 30)
        assertTrue(result.evidence.any { it.name == "aggressor_cvd" })
        assertFalse(result.mayBlockExecution)
    }

    @Test fun conflictingEvidenceIsReportedAsMixedNotAnExecutionVeto() {
        val tape = TapeReading(
            prints = 40, buyShare = 0.80, delta = 60.0, cvd = 90.0, cvdSlope = 0.60,
            priceChangePct = 0.0, cvd1m = 60.0, cvd5m = 90.0, cvd15m = 100.0,
            cvdSlope5m = 0.60, complete1m = true, complete5m = true,
            exchangeClassifiedShare = 1.0, largePrintDelta = 10.0
        )
        val absorption = AbsorptionEvent(
            side = -1, price = 1.25, aggressiveVolume = 100.0, avgDisplayed = 40.0,
            refillRatio = 2.5, shareOfAggression = 0.4, firstHitMs = 1L, lastHitMs = 2L,
            penetrationBps = 0.0, score = 1.5
        )
        val opposingDepth = DepthFlowReading(
            updates = 20, ofiShort = -10.0, ofiLong = -25.0, ofiNormalized = -0.50,
            bidAddedUsd = 50.0, bidCancelledUsd = 300.0, askAddedUsd = 500.0,
            askCancelledUsd = 40.0, bidConsumedUsd = 100.0, askConsumedUsd = 100.0,
            windowMs = 60_000L
        )
        val result = InstitutionalFootprintEngine.evaluate(
            OrderFlowSnapshot(tape, opposingDepth, absorption, streaming = true)
        )
        assertEquals(0, result.direction)
        assertTrue(result.contradictions.isNotEmpty())
        assertTrue(result.advisoryOnly)
        assertFalse(result.mayBlockExecution)
    }
}
