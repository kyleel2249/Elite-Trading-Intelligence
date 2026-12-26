package com.scalper.bot

import com.scalper.bot.data.DirectMarketData
import com.scalper.bot.data.Kline
import com.scalper.bot.data.OrderBook
import com.scalper.bot.data.BookEntry
import com.scalper.bot.data.MarketParsers
import com.scalper.bot.data.parseOrderBook
import com.scalper.bot.engine.LiveCandleAnalyzer
import com.scalper.bot.engine.MarketIntel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures are hand-written to match the documented response shapes; they are NOT captured live responses. */
class LiveMarketDataTest {
    private fun k(t: Long, c: Double, h: Double = c + 1, l: Double = c - 1, v: Double = 10.0) = Kline(t, c, h, l, c, v)

    @Test fun klinesAreSortedAscending() {
        val body = """{"code":"00000","data":[["2000","2","3","1","2.5","10","25"],["1000","1","2","0.5","1.5","8","12"]]}"""
        val out = DirectMarketData.parseKlines("bitget", body)
        assertEquals(listOf(1000L, 2000L), out.map { it.t })
        assertEquals(2.5, out[1].c, 1e-9)
    }

    @Test fun directKlineParserRejectsZeroAndMalformedOhlc() {
        val body = """{"code":"00000","data":[["1000","0","0","0","0","0"],["2000","10","8","9","11","5"],["3000","10","12","9","11","5"]]}"""
        val out = DirectMarketData.parseKlines("bitget", body)
        assertEquals(1, out.size)
        assertEquals(3000L, out.single().t)
    }

    @Test fun bitgetKlinesAndErrorEnvelope() {
        val ok = """{"code":"00000","data":[["1000","1","2","0.5","1.5","8","12"]]}"""
        assertEquals(1, DirectMarketData.parseKlines("bitget", ok).size)
        assertTrue(DirectMarketData.parseKlines("bitget", """{"code":"40001","data":[]}""").isEmpty())
    }

    @Test fun tickersAreNormalisedToPercentAndCarryTheIndexPrice() {
        val body = """{"code":"00000","data":[{"symbol":"SOLUSDT","lastPr":"101","change24h":"-0.02","fundingRate":"0.00005","indexPrice":"100"}]}"""
        val t = DirectMarketData.parseTickers("bitget", body).single()
        assertEquals(-2.0, t.change24hPct!!, 1e-9)
        assertEquals("Basis +1.000% vs index", MarketIntel.perpBasis(t.last, t.indexPrice))
        assertEquals("n/a", MarketIntel.perpBasis(t.last, null))
    }

    @Test fun orderBookParsersAndImbalance() {
        val direct = DirectMarketData.parseOrderBook("bitget", """{"code":"00000","data":{"bids":[["100","3"]],"asks":[["101","1"]]}}""")
        assertNotNull(direct)
        assertEquals(50.0, direct!!.imbalancePct(), 1e-9) // (3-1)/(3+1)
        val backend = MarketParsers.parseOrderBook("""{"ok":true,"bids":[{"p":10,"q":1}],"asks":[{"p":11,"q":3}]}""")
        assertEquals(-50.0, backend!!.imbalancePct(), 1e-9)
        assertNull(MarketParsers.parseOrderBook("""{"ok":false}"""))
        assertEquals(0.0, OrderBook(emptyList(), emptyList()).imbalancePct(), 0.0)
        assertEquals(OrderBook(listOf(BookEntry(1.0, 1.0)), emptyList()).bids.size, 1)
    }

    @Test fun urlBuildersRejectInjectedSymbols() {
        assertNull(DirectMarketData.klinesUrl("bitget", "BTCUSDT&category=spot", "1m", 10))
        assertNull(DirectMarketData.orderBookUrl("bitget", "btc", 5))
        assertNull(DirectMarketData.klinesUrl("kraken", "BTCUSDT", "1m", 10))
        assertTrue(DirectMarketData.klinesUrl("bitget", "BTCUSDT", "5m", 50)!!.contains("granularity=5m&limit=50"))
    }

    @Test fun analyzerProducesOneRowPerCandleWithSaneIndicators() {
        val rising = (0 until 60).map { k(1_700_000_000_000L + it * 60_000L, 100.0 + it) }
        val rows = LiveCandleAnalyzer.analyze(rising)
        assertEquals(60, rows.size)
        val last = rows.last()
        assertEquals(100f, last.rsi, 0.001f) // strictly rising closes => RSI 100
        assertTrue(last.ema20 > last.ema50)
        assertTrue(last.bbUpper >= last.close - 5f && last.bbLower <= last.close)
        assertTrue(last.atr > 0f)
        assertTrue(rows.all { it.rvol.isFinite() && it.macdHist.isFinite() })
        assertTrue(LiveCandleAnalyzer.analyze(emptyList()).isEmpty())
    }

    @Test fun analyzerFlatSeriesDoesNotProduceNaN() {
        val flat = (0 until 40).map { k(it * 60_000L, 50.0, 50.0, 50.0, 0.0) }
        val rows = LiveCandleAnalyzer.analyze(flat)
        assertTrue(rows.all { it.rsi.isFinite() && it.stochRsiK.isFinite() && it.vwap.isFinite() && it.rvol.isFinite() })
    }

    @Test fun correlationAndTrendHelpers() {
        val a = (0 until 30).map { k(it * 60_000L, 100.0 + (it % 5) * 2.0 + it * 0.1) }
        assertEquals(1.0, MarketIntel.returnCorrelation(a, a)!!, 1e-9)
        assertNull(MarketIntel.returnCorrelation(a.take(3), a.take(3)))
        assertEquals("1m↑ 5m↑ 15m↓ (67%)", MarketIntel.mtfAlignment(listOf("1m" to 1, "5m" to 1, "15m" to -1)))
        assertEquals("n/a", MarketIntel.mtfAlignment(emptyList()))
    }

    @Test fun smtDivergenceDetectsUnconfirmedHigh() {
        val base = (0 until 11).map { k(it * 60_000L, 100.0, 105.0, 95.0) }
        val ref = base + k(11 * 60_000L, 100.0, 104.0, 95.5) // reference fails to retake its high
        val own = base + k(11 * 60_000L, 108.0, 110.0, 96.0) // own makes a new high
        assertTrue(MarketIntel.smtDivergence(own, ref, "AAA", "BBB").startsWith("Bearish SMT"))
        assertTrue(MarketIntel.smtDivergence(own.take(3), ref.take(3), "AAA", "BBB").contains("insufficient"))
    }
}
