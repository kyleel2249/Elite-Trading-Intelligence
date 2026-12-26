package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForexAutoTradePolicyTest {
    @Test fun allowsOnlyTheDedicatedPerpetualAndMtfStrategy() {
        assertNull(ForexAutoTradePolicy.refusal("GBPUSDUSDT", "FOREX:MTF_BREAK_RETEST", "LONDON"))
        assertEquals(true, ForexAutoTradePolicy.refusal("GBPUSDT", "FOREX:MTF_BREAK_RETEST", "NEW_YORK") != null)
        assertEquals(true, ForexAutoTradePolicy.refusal("GBPUSDUSDT", "DEPT:FOREX:DAY", "LONDON") != null)
        for (symbol in listOf("EURUSD", "USDJPYUSDT", "EURUSDT", "GBPUSD.s", "BTCUSDT", "XAUTUSDT")) {
            assertEquals("$symbol must be blocked", true, ForexAutoTradePolicy.refusal(symbol, "FOREX:MTF_BREAK_RETEST", "LONDON") != null)
        }
        for (strategy in listOf("FOREX:SCALP_EMA_MOMENTUM", "FXBR:GBPUSD")) {
            assertEquals("$strategy must be blocked", true, ForexAutoTradePolicy.refusal("GBPUSDUSDT", strategy, "LONDON") != null)
        }
    }

    @Test fun everySessionMayEnter() {
        assertNull(ForexAutoTradePolicy.refusal("GBPUSDUSDT", "FOREX:MTF_BREAK_RETEST", "ASIA"))
        assertNull(ForexAutoTradePolicy.refusal("GBPUSDUSDT", "FOREX:MTF_BREAK_RETEST", "LONDON"))
        assertNull(ForexAutoTradePolicy.refusal("GBPUSDUSDT", "FOREX:MTF_BREAK_RETEST", "NEW_YORK"))
        assertEquals(true, ForexAutoTradePolicy.refusal("GBPUSDUSDT", "FOREX:MTF_BREAK_RETEST", null) != null)
        assertEquals(true, ForexAutoTradePolicy.refusal("GBPUSDUSDT", "FOREX:MTF_BREAK_RETEST", "UNKNOWN") != null)
    }

    @Test fun entryGateBlocksOtherSymbolsEvenWithoutStrategyId() {
        assertEquals(true, ForexAutoTradePolicy.refusal("BTCUSDT", null, "LONDON") != null)
        assertEquals(true, ForexAutoTradePolicy.refusal("EURUSD", null, "LONDON") != null)
        assertEquals(true, ForexAutoTradePolicy.refusal("GBPUSDUSDT", null, "LONDON") != null)
    }
}
