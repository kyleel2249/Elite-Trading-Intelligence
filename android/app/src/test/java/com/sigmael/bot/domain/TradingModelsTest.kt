package com.sigmael.bot.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TradingModelsTest {
    @Test
    fun marketBarRejectsImpossiblePricesAndNegativeVolume() {
        val valid = MarketBar(1L, 100.0, 105.0, 98.0, 103.0, 12.0)
        val invalid = MarketBar(1L, 100.0, 99.0, 98.0, 103.0, -1.0)
        assertTrue(valid.isValid())
        assertFalse(invalid.isValid())
    }

    @Test
    fun marketSnapshotRequiresFreshNonFutureData() {
        val fresh = MarketSnapshot("BTCUSDT", "1m", "bitget", emptyList(), 9_000L, 2_000L)
        val stale = fresh.copy(receivedAtMillis = 6_000L)
        val future = fresh.copy(receivedAtMillis = 12_000L)

        assertTrue(fresh.isFresh(10_000L))
        assertFalse(stale.isFresh(10_000L))
        assertFalse(future.isFresh(10_000L))
    }

    @Test
    fun agentConfidenceMustBeFiniteAndWithinUnitInterval() {
        assertTrue(AgentVote("atlas", "analyst", TradeDirection.LONG, 0.72, "confluence", 1L).hasValidConfidence())
        assertFalse(AgentVote("atlas", "analyst", TradeDirection.LONG, 1.2, "invalid", 1L).hasValidConfidence())
        assertFalse(AgentVote("atlas", "analyst", TradeDirection.LONG, Double.NaN, "invalid", 1L).hasValidConfidence())
    }
}
