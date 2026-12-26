package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForexStrategyAssignmentsTest {
    @Test fun assignsExistingDayBots() {
        assertEquals(setOf("day_atlas", "day_vega", "day_vector", "day_lyra", "day_sage"), ForexStrategyAssignments.assignedBotIds())
        assertEquals("execution_agent", ForexStrategyAssignments.EXECUTION_OWNER)
    }

    @Test fun whitelistIsForexScoped() {
        assertFalse(ForexStrategyAssignments.supports("GBPUSD"))
        assertFalse(ForexStrategyAssignments.supports("GBPUSDT"))
        assertTrue(ForexStrategyAssignments.supports("GBPUSDUSDT"))
        assertFalse(ForexStrategyAssignments.supports("EURUSDT"))
        assertFalse(ForexStrategyAssignments.supports("AUDUSDT"))
        assertFalse(ForexStrategyAssignments.supports("JPYUSDT"))
        assertFalse(ForexStrategyAssignments.supports("BTCUSDT"))
        assertFalse(ForexStrategyAssignments.supports("EURUSD"))
        assertFalse(ForexStrategyAssignments.supports("XAUTUSDT"))
    }

    @Test fun onlyTheDedicatedMtfStrategyIsEligibleForThePerpetual() {
        assertEquals("FOREX:MTF_BREAK_RETEST", ForexMultiTimeframeBreakRetest.STRATEGY_ID)
        assertEquals("forex_mtf_break_retest", ForexMultiTimeframeBreakRetest.TAG)
        assertEquals(setOf("GBPUSDUSDT"), ForexMultiTimeframeBreakRetest.SUPPORTED_PAIRS)
    }

    @Test fun gbpUsdFamilyIsDedicatedToTheMtfStrategy() {
        for (s in listOf("GBPUSD", "GBPUSDT", "GBPUSD.s", "gbpusd.pro")) assertFalse(s, ForexStrategyAssignments.isDedicatedPair(s))
        assertTrue(ForexStrategyAssignments.isDedicatedPair("GBPUSDUSDT"))
        for (s in listOf("EURUSD", "EURUSDT", "GBPJPY", "EURGBP", "BTCUSDT")) assertFalse(s, ForexStrategyAssignments.isDedicatedPair(s))
    }
}
