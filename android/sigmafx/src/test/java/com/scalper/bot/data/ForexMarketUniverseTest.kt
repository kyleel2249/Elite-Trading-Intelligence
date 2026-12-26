package com.scalper.bot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForexMarketUniverseTest {
    @Test fun onlyGbpUsdIsInTheStrategyUniverse() {
        assertEquals(setOf("GBPUSD"), ForexMarketUniverse.SPOT_PAIRS)
        assertEquals(setOf("GBPUSDUSDT"), ForexMarketUniverse.STRATEGY_PAIRS)
        assertFalse(ForexMarketUniverse.isForexStrategyPair("GBPUSD"))
        assertTrue(ForexMarketUniverse.isForexStrategyPair("GBPUSDUSDT"))
        for (s in listOf("EURUSD", "AUDCAD", "EURGBP", "EURJPY", "USDJPYUSDT", "EURUSDUSDT", "BTCUSDT"))
            assertFalse(s, ForexMarketUniverse.isForexStrategyPair(s))
    }

    @Test fun onlyTheCanonicalGbpUsdPerpetualIsTradable() {
        for (s in listOf("GBPUSDUSDT", "gbpusdusdt")) assertTrue(s, ForexMarketUniverse.isBitgetForexPerpetual(s))
        assertFalse("GBPUSDT", ForexMarketUniverse.isBitgetForexPerpetual("GBPUSDT"))
        for (s in listOf("EURUSDUSDT", "USDJPYUSDT", "AUDUSDUSDT", "EURGBPUSDT", "EURUSDT", "BRLUSDT",
            "USDBRLUSDT", "BTCUSDT", "SOLUSDT", "XAUTUSDT", "SOPHUSDT", ""))
            assertFalse(s, ForexMarketUniverse.isBitgetForexPerpetual(s))
    }

    @Test fun displayAndMajorRecognitionAreLimitedToGbpUsd() {
        assertEquals("GBP/USD", ForexMarketUniverse.displayPair("GBPUSDUSDT"))
        assertEquals("GBP/USD", ForexMarketUniverse.displayPair("GBPUSDT"))
        assertEquals("USDJPYUSDT", ForexMarketUniverse.displayPair("USDJPYUSDT"))
        assertEquals("SOLUSDT", ForexMarketUniverse.displayPair("SOLUSDT"))
        assertFalse(ForexMarketUniverse.isMajor("GBPUSD"))
        assertTrue(ForexMarketUniverse.isMajor("GBPUSDUSDT"))
        for (s in listOf("EURUSD", "GBPUSD.s", "USDJPYUSDT", "GBPJPYUSDT", "AUDUSD.pro"))
            assertFalse(s, ForexMarketUniverse.isMajor(s))
    }

    @Test fun contractCandidatesNeverResolveAnotherTradingInstrument() {
        assertTrue(ForexMarketUniverse.contractCandidates("GBPUSDT").isEmpty())
        assertEquals(listOf("GBPUSDUSDT"), ForexMarketUniverse.contractCandidates("gbpusdusdt"))
        assertEquals(listOf("GBPUSD"), ForexMarketUniverse.contractCandidates("GBPUSD"))
        for (s in listOf("EURUSDT", "BRLUSDT", "USDJPYUSDT", "SOLUSDT"))
            assertTrue(s, ForexMarketUniverse.contractCandidates(s).isEmpty())
    }

    @Test fun marketDisplayKeepsGbpUsdPerpetualCanonical() {
        assertEquals("GBP/USD", ForexMarketUniverse.displayPair("GBPUSDUSDT"))
        assertEquals("GBPUSDUSDT", ForexMarketUniverse.activeBitgetForexPerpetuals(
            listOf(
                Instrument("GBPUSDUSDT", "bitget", "GBP", "USDT", 0.00001, 1.0, 1.0, 100000.0, 5.0, 100.0, 1.0),
                Instrument("EURUSDUSDT", "bitget", "EUR", "USDT", 0.00001, 1.0, 1.0, 100000.0, 5.0, 100.0, 1.0)
            )
        ).single())
    }
}
