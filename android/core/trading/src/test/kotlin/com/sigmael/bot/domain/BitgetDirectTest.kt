package com.sigmael.bot.domain

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BitgetDirectTest {
    private class Fake(private val dropOrder: Boolean = false, private val position: Boolean = false) : BitgetTransport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        var headers: Map<String, String> = emptyMap()

        override fun send(method: String, url: String, headers: Map<String, String>, body: String?): HttpReply {
            val path = url.removePrefix("https://api.bitget.com")
            calls += Triple(method, path, body)
            if ("ACCESS-KEY" in headers) this.headers = headers
            val data = when {
                "public/time" in path -> """{"serverTime":"5000"}"""
                "market/contracts" in path -> """[{"volumePlace":"2","sizeMultiplier":"0.01","minTradeNum":"0.01","minTradeUSDT":"5","pricePlace":"2","priceEndStep":"1","minLever":"1","maxLever":"100"}]"""
                "market/ticker" in path -> """[{"lastPr":"2000"}]"""
                "account/account?" in path -> """{"marginMode":"crossed","posMode":"one_way_mode"}"""
                "all-position" in path -> if (position) """[{"symbol":"XAUUSDT","holdSide":"long","total":"0.02","openPriceAvg":"2000","markPrice":"2001","posMode":"one_way_mode","marginCoin":"USDT"}]""" else "[]"
                "orders-plan-pending" in path -> """{"entrustedList":[]}"""
                "place-order" in path -> { if (dropOrder) throw IOException("dropped"); """{"orderId":"42"}""" }
                else -> "{}"
            }
            return HttpReply(200, """{"code":"00000","data":$data}""")
        }
    }

    private val keys = BitgetKeys("k", "s", "p")
    private fun order(quantity: Double = 0.0299, takeProfit: Double? = null) =
        DirectOrder("XAUUSDT", true, 2000.0, quantity, takeProfit, 3, "isolated", "eti0123456789abcdef")

    @Test fun `signature matches the HMAC SHA256 base64 standard`() {
        // RFC-style vector: HMAC-SHA256("key", "The quick brown fox jumps over the lazy dog")
        assertEquals("97yD9DBThCSxMpjmqm+xQ+9NWaFJRhdZl0edvC0aPNg=", BitgetDirect.sign("key", "The quick brown fox ", "jumps over ", "the lazy ", "dog"))
    }

    @Test fun `places a signed order with the size rounded down and account settings applied first`() {
        val fake = Fake()
        assertEquals("42", BitgetDirect(keys, fake, false) { 1000 }.place(order(takeProfit = 2050.0), 100.0))
        val posts = fake.calls.filter { it.first == "POST" }
        assertEquals(listOf("set-margin-mode", "set-leverage", "place-order"), posts.map { it.second.substringAfterLast('/') })
        val body = JSONObject(posts.last().third!!)
        assertEquals("0.02", body.getString("size"))
        assertEquals("open", body.getString("tradeSide"))
        assertEquals("2050.00", body.getString("presetStopSurplusPrice"))
        assertEquals("5000", fake.headers["ACCESS-TIMESTAMP"])
        assertEquals(BitgetDirect.sign("s", "5000", "POST", "/api/v2/mix/order/place-order", posts.last().third!!), fake.headers["ACCESS-SIGN"])
    }

    @Test fun `refuses over the phone limit, under the minimum and outside the three portfolios before any write`() {
        val fake = Fake()
        val client = BitgetDirect(keys, fake, false)
        for (bad in listOf(order(1.0), order(0.001), order().copy(symbol = "BTCUSDT"), order().copy(leverage = 500))) {
            assertTrue(runCatching { client.place(bad, 100.0) }.exceptionOrNull() is BitgetDirectException)
        }
        assertFalse(fake.calls.any { it.first == "POST" })
    }

    @Test fun `a lost order reply is reported as unknown and never resent`() {
        val fake = Fake(dropOrder = true)
        val error = runCatching { BitgetDirect(keys, fake, false).place(order(), 100.0) }.exceptionOrNull() as BitgetDirectException
        assertFalse(error.definite)
        assertEquals(1, fake.calls.count { "place-order" in it.second })
    }

    @Test fun `an open position gets a trailing order beyond breakeven`() {
        val fake = Fake(position = true)
        assertEquals(1, BitgetDirect(keys, fake, false).enforceTpsl().size)
        val body = JSONObject(fake.calls.last { "place-tpsl-order" in it.second }.third!!)
        assertEquals("moving_plan", body.getString("planType"))
        assertEquals("buy", body.getString("holdSide"))
        assertTrue(Tpsl.compliant(body, 2000.0, true))
    }

    @Test fun `only public market paths are read for the planner`() {
        val client = BitgetDirect(keys, Fake())
        client.publicRead("/api/v3/market/orderbook?category=USDT-FUTURES&symbol=XAUUSDT&limit=100")
        assertTrue(runCatching { client.publicRead("/api/v2/mix/account/accounts?productType=USDT-FUTURES") }.isFailure)
    }

    @Test fun `a unified account places through api v3 with the position side`() {
        val calls = mutableListOf<Pair<String, String?>>()
        val transport = BitgetTransport { _, url, _, body ->
            val path = url.removePrefix("https://api.bitget.com")
            calls += path to body
            val data = when {
                "public/time" in path -> """{"serverTime":"5000"}"""
                "market/contracts" in path -> """[{"volumePlace":"2","pricePlace":"2","minLever":"1","maxLever":"100"}]"""
                "account/settings" in path -> """{"holdMode":"hedge_mode"}"""
                else -> """{"orderId":"42"}"""
            }
            HttpReply(200, """{"code":"00000","data":$data}""")
        }
        assertEquals("42", BitgetDirect(keys, transport).place(order(), 100.0))
        val body = JSONObject(calls.last { it.first == "/api/v3/trade/place-order" }.second!!)
        assertEquals("long", body.getString("posSide"))
        assertEquals("0.02", body.getString("qty"))
        assertFalse(calls.any { "/api/v2/mix/account" in it.first || "/api/v2/mix/order" in it.first })
    }
}
