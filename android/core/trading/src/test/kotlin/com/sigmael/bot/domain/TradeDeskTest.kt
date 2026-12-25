package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeDeskTest {
    private val live = OrderTicket("XAUUSDT", DeskMode.LIVE, true, false, 0.01, null, 90.0, 110.0)

    @Test
    fun onlyGoldGbpAndEurPortfoliosAreAccepted() {
        assertEquals(listOf("XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"), TradeRules.PORTFOLIO_SYMBOLS)
        assertEquals("XAUUSDT", TradeRules.normalizePair(" gold "))
        assertEquals("XAUUSDT", TradeRules.normalizePair("XAU/USD"))
        assertEquals("GBPUSDUSDT", TradeRules.normalizePair("gbp/usd"))
        assertEquals("EURUSDUSDT", TradeRules.normalizePair("EUR/USD"))
        assertTrue(TradeRules.FOREX_PERPETUALS.all(TradeRules::isForex))
        assertNull(TradeRules.normalizePair("BTCUSDT"))
        assertNull(TradeRules.normalizePair("USDJPY"))
        assertNull(TradeRules.normalizePair("XAGUSD"))
        assertNull(TradeRules.normalizePair("CL"))
        assertNull(TradeRules.normalizePair("BTC?"))
        assertNull(TradeRules.positive("0"))
        assertNull(TradeRules.positive("NaN"))
        assertEquals(1.5, TradeRules.positive("1.5")!!, 0.0)
    }

    @Test
    fun eachPortfolioHasOneStrategyAndExactlyTwoDirectionalAgents() {
        val expected = listOf(
            listOf("XAUUSDT", "intraday", "gold_day_long", "gold_scalper_short"),
            listOf("GBPUSDUSDT", "swing", "gbp_day_long", "gbp_scalper_short"),
            listOf("EURUSDUSDT", "position", "eur_day_long", "eur_scalper_short")
        )
        assertEquals(3, TradeRules.PORTFOLIOS.size)
        TradeRules.PORTFOLIOS.forEachIndexed { index, portfolio ->
            assertEquals(expected[index][0], portfolio.symbol)
            assertEquals(expected[index][1], TradeRules.strategyFor(portfolio.symbol))
            assertEquals(expected[index][2], TradeRules.agentFor(portfolio.symbol, true))
            assertEquals(expected[index][3], TradeRules.agentFor(portfolio.symbol, false))
        }
        assertNull(TradeRules.strategyFor("BTCUSDT"))
        assertNull(TradeRules.agentFor("BTCUSDT", true))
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
    fun unsupportedInstrumentsAreRejectedBeforeOrderEntry() {
        val unsupported = live.copy(symbol = "BTCUSDT")
        assertEquals("Only Gold, GBP and EUR portfolios are enabled.", TradeRules.problem(unsupported, 100.0))
    }

    @Test
    fun demoOrdersNeedOnlyQuantityAndLimitPrice() {
        val demo = OrderTicket("GBPUSDUSDT", DeskMode.DEMO, true, false, 1.0, null, null, null)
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
    fun onlyGoldIsEnabledAsACommodityPortfolio() {
        assertEquals("XAUUSDT", TradeRules.normalizePair("XAUUSD"))
        assertEquals(listOf("XAUUSDT" to "Gold"), TradeRules.COMMODITY_PERPETUALS)
    }
}
