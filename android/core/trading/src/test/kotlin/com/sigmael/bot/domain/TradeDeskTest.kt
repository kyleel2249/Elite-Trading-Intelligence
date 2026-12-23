package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeDeskTest {
    private val live = OrderTicket("BTCUSDT", DeskMode.LIVE, true, false, 0.01, null, 90.0, 110.0)

    @Test
    fun pairsAndNumbersAreValidated() {
        assertEquals("BTCUSDT", TradeRules.normalizePair(" btcusdt "))
        assertEquals("BTCUSDT", TradeRules.normalizePair("BTC/USDT"))
        assertEquals("EURUSDUSDT", TradeRules.normalizePair("eur/usd"))
        assertEquals("USDJPYUSDT", TradeRules.normalizePair("USDJPY"))
        assertTrue(TradeRules.FOREX_PERPETUALS.all(TradeRules::isForex))
        assertTrue(!TradeRules.isForex("BTCUSDT") && !TradeRules.isForex("USDUSDUSDT"))
        assertNull(TradeRules.normalizePair("BTC?"))
        assertNull(TradeRules.positive("0"))
        assertNull(TradeRules.positive("NaN"))
        assertEquals(1.5, TradeRules.positive("1.5")!!, 0.0)
    }

    @Test
    fun liveOrdersNeedCorrectlyPlacedProtection() {
        assertNull(TradeRules.problem(live, 100.0))
        assertNotNull(TradeRules.problem(live.copy(stopLoss = null), 100.0))
        assertNotNull(TradeRules.problem(live.copy(takeProfit = null), 100.0))
        assertNotNull(TradeRules.problem(live.copy(stopLoss = 105.0), 100.0))
        assertNotNull(TradeRules.problem(live.copy(buy = false), 100.0))
        assertNull(TradeRules.problem(live.copy(buy = false, stopLoss = 110.0, takeProfit = 90.0), 100.0))
    }

    @Test
    fun demoOrdersNeedOnlyQuantityAndLimitPrice() {
        val demo = OrderTicket("BTCUSDT", DeskMode.DEMO, true, false, 1.0, null, null, null)
        assertNull(TradeRules.problem(demo))
        assertNotNull(TradeRules.problem(demo.copy(quantity = null)))
        assertNotNull(TradeRules.problem(demo.copy(limit = true)))
    }

    @Test
    fun orderIdsMatchTheWorkerFormat() {
        val id = TradeRules.clientOrderId(ByteArray(12) { (it * 37).toByte() })
        assertTrue(Regex("^eti[a-f0-9]{8,32}$").matches(id))
    }

    @Test
    fun commodityNamesResolveToFuturesContracts() {
        assertEquals("XAUUSDT", TradeRules.normalizePair("XAUUSD"))
        assertEquals("CLUSDT", TradeRules.normalizePair("cl"))
        assertEquals("USDBRLUSDT", TradeRules.normalizePair("usd/brl"))
        TradeRules.COMMODITY_PERPETUALS.forEach { (symbol, _) -> assertEquals(symbol, TradeRules.normalizePair(symbol)) }
    }
}
