package com.scalper.bot.trading

import org.junit.Assert.*
import org.junit.Test

class OrderFlowSniperTest {
    private fun buyerSnapshot(): OrderFlowSnapshot {
        val tape = TapeReading(prints=40, buyShare=0.78, delta=56.0, cvd=90.0, cvdSlope=0.56, priceChangePct=0.03,
            cvd1m=56.0, cvd5m=90.0, cvd15m=110.0, cvdSlope5m=0.60, complete1m=true, complete5m=true,
            exchangeClassifiedShare=1.0, largePrintDelta=20.0)
        val depth = DepthFlowReading(updates=20, ofiShort=12.0, ofiLong=30.0, ofiNormalized=0.65,
            bidAddedUsd=500.0, bidCancelledUsd=50.0, askAddedUsd=40.0, askCancelledUsd=300.0,
            bidConsumedUsd=200.0, askConsumedUsd=100.0, windowMs=60_000L)
        return OrderFlowSnapshot(tape, depth, null, streaming=true)
    }

    @Test fun alignedFlowSupportsLongWithoutExecutionAuthority() {
        val result = OrderFlowSniper.evaluate("LONG", buyerSnapshot(), 123L)
        assertEquals(SniperFlowRead.SUPPORTIVE, result.read)
        assertTrue(result.alignmentScore > 50)
        assertTrue(result.advisoryOnly)
        assertFalse(result.mayBlockExecution)
        assertFalse(result.mayDelayExecution)
        assertEquals(123L, result.evaluatedAtMs)
    }

    @Test fun counterflowWarnsOnShortButDoesNotVetoIt() {
        val result = OrderFlowSniper.evaluate("SHORT", buyerSnapshot())
        assertEquals(SniperFlowRead.COUNTERFLOW, result.read)
        assertTrue(result.alignmentScore < 50)
        assertFalse(result.mayBlockExecution)
        assertFalse(result.mayDelayExecution)
    }

    @Test fun missingFlowIsNeutralAndLeavesMtfExecutionUnaffected() {
        val result = OrderFlowSniper.evaluate("LONG", OrderFlowSnapshot(null, null, null, streaming=false))
        assertEquals(SniperFlowRead.UNAVAILABLE, result.read)
        assertEquals(50, result.alignmentScore)
        assertFalse(result.mayBlockExecution)
        assertFalse(result.mayDelayExecution)
        assertTrue(result.summary.contains("unaffected"))
    }

    @Test fun invalidSideCannotManufactureDirectionalAdvice() {
        val result = OrderFlowSniper.evaluate("BUY", buyerSnapshot())
        assertEquals(SniperFlowRead.UNAVAILABLE, result.read)
        assertFalse(result.mayBlockExecution)
    }

    @Test fun realizedOutcomeUsesNetExchangePnl() {
        assertEquals("WIN", OrderFlowSniper.realizedOutcome(0.01))
        assertEquals("LOSS", OrderFlowSniper.realizedOutcome(-0.01))
        assertEquals("FLAT", OrderFlowSniper.realizedOutcome(0.0))
        assertEquals("UNAVAILABLE", OrderFlowSniper.realizedOutcome(Double.NaN))
    }
    @Test fun auditFlowIdIsStableAcrossProcessRestarts() {
        assertEquals("order:client-123", OrderFlowSniper.auditFlowId("client-123"))
    }

    @Test fun assessmentSerializesAsAdvisoryEvidence() {
        val json = OrderFlowSniper.evaluate("LONG", buyerSnapshot()).toJson()
        assertTrue(json.getBoolean("advisoryOnly"))
        assertFalse(json.getBoolean("mayBlockExecution"))
        assertFalse(json.getBoolean("mayDelayExecution"))
        assertEquals("relative_flow_alignment_not_win_probability", json.getString("scoreMeaning"))
    }
}
