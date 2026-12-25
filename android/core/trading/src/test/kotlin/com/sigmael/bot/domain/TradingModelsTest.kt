package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TradingModelsTest {
    private fun bar(time: Long = 9_000L) = MarketBar(time, 100.0, 101.0, 99.0, 100.5, 10.0)

    @Test
    fun marketBarRejectsImpossiblePricesAndNegativeVolume() {
        val valid = bar()
        val invalid = MarketBar(1L, 100.0, 99.0, 98.0, 103.0, -1.0)
        assertTrue(valid.isValid())
        assertFalse(invalid.isValid())
    }

    @Test
    fun marketSnapshotRequiresFreshNonFutureReceivedAndCandleData() {
        val fresh = MarketSnapshot("BTCUSDT", "1m", "bitget", listOf(bar()), 9_000L, 2_000L)
        val staleReceipt = fresh.copy(receivedAtMillis = 6_000L)
        val futureReceipt = fresh.copy(receivedAtMillis = 12_000L)
        val staleCandle = fresh.copy(bars = listOf(bar(1_000L)))
        val futureCandle = fresh.copy(bars = listOf(bar(12_000L)))

        assertTrue(fresh.isFresh(10_000L))
        assertFalse(staleReceipt.isFresh(10_000L))
        assertFalse(futureReceipt.isFresh(10_000L))
        assertFalse(staleCandle.isFresh(10_000L))
        assertFalse(futureCandle.isFresh(10_000L))
        assertFalse(fresh.copy(bars = emptyList()).isFresh(10_000L))
    }

    @Test
    fun nativeTradingUniverseContainsOnlyGoldGbpAndEur() {
        assertTrue(TradeRules.isAllowedPortfolioSymbol("XAUUSDT"))
        assertTrue(TradeRules.isAllowedPortfolioSymbol("GBPUSDUSDT"))
        assertTrue(TradeRules.isAllowedPortfolioSymbol("EURUSDUSDT"))
        assertTrue(TradeRules.isAllowedPortfolioSymbol(" xauusdt "))
        assertFalse(TradeRules.isAllowedPortfolioSymbol("BTCUSDT"))
        assertFalse(TradeRules.isAllowedPortfolioSymbol("SOLUSDT"))
        assertFalse(TradeRules.isAllowedPortfolioSymbol("USDJPYUSDT"))
    }

    @Test
    fun nativePortfolioAssignmentsAreExclusiveAndDirectional() {
        assertEquals("intraday", TradeRules.strategyFor("XAUUSDT"))
        assertEquals("swing", TradeRules.strategyFor("GBPUSDUSDT"))
        assertEquals("position", TradeRules.strategyFor("EURUSDUSDT"))
        assertEquals("gold_day_long", TradeRules.agentFor("XAUUSDT", true))
        assertEquals("gold_scalper_short", TradeRules.agentFor("XAUUSDT", false))
        assertEquals("gbp_day_long", TradeRules.agentFor("GBPUSDUSDT", true))
        assertEquals("gbp_scalper_short", TradeRules.agentFor("GBPUSDUSDT", false))
        assertEquals("eur_day_long", TradeRules.agentFor("EURUSDUSDT", true))
        assertEquals("eur_scalper_short", TradeRules.agentFor("EURUSDUSDT", false))
        assertEquals(null, TradeRules.strategyFor("BTCUSDT"))
        assertEquals(null, TradeRules.agentFor("BTCUSDT", true))
    }
    @Test
    fun agentConfidenceMustBeFiniteAndWithinUnitInterval() {
        assertTrue(AgentVote("atlas", "analyst", TradeDirection.LONG, 0.72, "confluence", 1L).hasValidConfidence())
        assertFalse(AgentVote("atlas", "analyst", TradeDirection.LONG, 1.2, "invalid", 1L).hasValidConfidence())
        assertFalse(AgentVote("atlas", "analyst", TradeDirection.LONG, Double.NaN, "invalid", 1L).hasValidConfidence())
    }
}
