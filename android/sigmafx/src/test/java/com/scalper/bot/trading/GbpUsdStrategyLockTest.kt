package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GbpUsdStrategyLockTest {
    private val mtf = ForexStrategyAssignments.STRATEGY_ID
    private val gbp = listOf("GBPUSD", "gbpusd", "GBPUSDT", "GBPUSDUSDT", "GBPUSD.s", "gbpusd.pro", " GBPUSDUSDT ")

    @Test fun strategyIsTheExistingMultiTimeframeBreakRetest() {
        assertEquals("FOREX:MTF_BREAK_RETEST", GbpUsdStrategyLock.STRATEGY_ID)
        assertEquals("GBPUSD Multi-Timeframe Strategy", GbpUsdStrategyLock.STRATEGY_NAME)
    }

    @Test fun everySpellingOfTheMarketIsLocked() {
        gbp.forEach { assertTrue(it, GbpUsdStrategyLock.isGbpUsd(it)) }
        listOf("EURUSD", "EURGBP", "GBPJPY", "USDJPYUSDT", "BTCUSDT", "", null).forEach { assertFalse(it.toString(), GbpUsdStrategyLock.isGbpUsd(it)) }
    }

    @Test fun onlyCanonicalPerpetualAndMtfStrategyMayOpenEntries() {
        assertNull(GbpUsdStrategyLock.refusal("GBPUSDUSDT", mtf))
        assertTrue(GbpUsdStrategyLock.allows("GBPUSDUSDT", mtf))
        // GBPUSDT is the legacy alias and is normalized to the perpetual before the check.
        assertTrue(GbpUsdStrategyLock.allows("GBPUSDT", mtf))
        for (symbol in gbp.filter { it.trim().uppercase() != "GBPUSDUSDT" && it.trim().uppercase() != "GBPUSDT" }) {
            assertNotNull(symbol, GbpUsdStrategyLock.refusal(symbol, mtf))
            assertFalse(GbpUsdStrategyLock.allows(symbol, mtf))
        }
        // Department strategies are not the approved GBPUSD MTF strategy.
        assertFalse(GbpUsdStrategyLock.allows("GBPUSDUSDT", "DEPT:DAY:day_vector"))
        assertFalse(GbpUsdStrategyLock.allows("GBPUSDUSDT", "DEPT:SCALPING:x"))
        for (other in listOf("FOREX:SCALP_EMA_MOMENTUM", "FXBR:GBPUSD", "bollinger_rsi_reversion", "")) {
            assertNotNull(other, GbpUsdStrategyLock.refusal("GBPUSDUSDT", other))
            assertFalse(GbpUsdStrategyLock.allows("GBPUSDUSDT", other))
        }
    }

    @Test fun nonTargetAndManualIntentsCannotBypassTheDedicatedStrategy() {
        assertNotNull(GbpUsdStrategyLock.refusal("EURUSDUSDT", "FOREX:SCALP_EMA_MOMENTUM"))
        assertNotNull(GbpUsdStrategyLock.refusal("USDJPY.s", "FXBR:USDJPY"))
        assertNotNull(GbpUsdStrategyLock.refusal("GBPUSDUSDT", null))
        assertNull(GbpUsdStrategyLock.automatedRefusal("GBPUSDUSDT", mtf, automated = false))
        assertNotNull(GbpUsdStrategyLock.automatedRefusal("EURUSDUSDT", "FOREX:SCALP_EMA_MOMENTUM", automated = true))
    }

    @Test fun anAutomatedOrderWithoutTheStrategyIsRefused() {
        assertNotNull(GbpUsdStrategyLock.automatedRefusal("GBPUSDUSDT", null, automated = true))
        assertNotNull(GbpUsdStrategyLock.automatedRefusal("GBPUSD.s", "DEPT:DAY:day_vector", automated = true))
        assertNull(GbpUsdStrategyLock.automatedRefusal("GBPUSDUSDT", mtf, automated = true))
    }

    @Test fun allNonTargetInstrumentsStayOutOfEveryScanner() {
        assertFalse(GbpUsdStrategyLock.disabledFor("GBPUSDUSDT"))
        for (symbol in listOf("GBPUSD", "GBPUSD.s", "EURUSDUSDT", "USDJPYUSDT", "BTCUSDT", "XAUTUSDT", "EURUSD.s"))
            assertTrue(symbol, GbpUsdStrategyLock.disabledFor(symbol))
    }

    @Test fun legacyGbpUsdtIsNamedAsTheRealPerpetual() {
        assertEquals("GBPUSDUSDT", GbpUsdStrategyLock.canonicalSymbol("GBPUSDT"))
        assertEquals("GBPUSDUSDT", GbpUsdStrategyLock.canonicalSymbol("gbpusdt"))
        assertEquals("GBPUSDUSDT", GbpUsdStrategyLock.canonicalSymbol("GBPUSDUSDT"))
        assertEquals("GBPUSD.s", GbpUsdStrategyLock.canonicalSymbol("GBPUSD.s"))
        assertEquals("EURUSDT", GbpUsdStrategyLock.canonicalSymbol("EURUSDT"))
    }

    @Test fun theMultiTimeframeEvaluatorSupportsOnlyTheCanonicalPerpetual() {
        assertEquals(setOf("GBPUSDUSDT"), ForexMultiTimeframeBreakRetest.SUPPORTED_PAIRS)
        assertTrue(ForexMultiTimeframeBreakRetest.SUPPORTED_PAIRS.contains("GBPUSDUSDT"))
        listOf("GBPUSD", "GBPUSDT", "GBPUSD.s").forEach { assertFalse(it, ForexMultiTimeframeBreakRetest.SUPPORTED_PAIRS.contains(it)) }
        assertTrue(com.scalper.bot.data.ForexMarketUniverse.isForexStrategyPair("GBPUSDUSDT"))
        assertFalse(com.scalper.bot.data.ForexMarketUniverse.isForexStrategyPair("EURUSDUSDT"))
    }
}
