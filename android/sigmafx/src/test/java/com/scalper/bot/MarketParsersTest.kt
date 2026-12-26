package com.scalper.bot

import com.scalper.bot.data.MarketParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketParsersTest {
    @Test fun parsesKlines() {
        val body = """{"ok":true,"candles":[{"t":1,"o":1.0,"h":2.0,"l":0.5,"c":1.5,"v":10},{"t":2,"o":1.5,"h":2.5,"l":1.0,"c":2.0,"v":12}]}"""
        val k = MarketParsers.parseKlines(body)
        assertEquals(2, k.size)
        assertEquals(2.0, k[1].c, 0.0)
    }

    @Test fun errorEnvelopeYieldsEmpty() {
        assertTrue(MarketParsers.parseKlines("""{"ok":false,"error":"x"}""").isEmpty())
        assertTrue(MarketParsers.parseTickers("""{"ok":false}""").isEmpty())
    }

    @Test fun rejectsZeroAndMalformedOhlcCandles() {
        val body = """{"ok":true,"candles":[{"t":1,"o":0,"h":0,"l":0,"c":0,"v":0},{"t":2,"o":10,"h":12,"l":9,"c":11,"v":5},{"t":3,"o":10,"h":8,"l":9,"c":11,"v":5}]}"""
        val candles = MarketParsers.parseKlines(body)
        assertEquals(1, candles.size)
        assertEquals(2L, candles.single().t)
    }

    @Test fun parsesTickersWithNulls() {
        val t = MarketParsers.parseTickers("""{"ok":true,"tickers":[{"symbol":"BTCUSDT","last":94000.5,"change24hPct":null,"fundingRate":0.0001}]}""")
        assertEquals("BTCUSDT", t[0].symbol)
        assertNull(t[0].change24hPct)
        assertEquals(0.0001, t[0].fundingRate!!, 1e-12)
    }

    @Test fun parsesOrderResult() {
        val ok = MarketParsers.parseOrderResult("""{"ok":true,"mode":"forward","message":"simulated","exchangeOrderId":null}""")
        assertTrue(ok.accepted); assertEquals("forward", ok.mode); assertNull(ok.exchangeOrderId)
        val bad = MarketParsers.parseOrderResult("""{"ok":false,"error":"risk"}""")
        assertFalse(bad.accepted); assertEquals("risk", bad.message)
    }
}
