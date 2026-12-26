package com.scalper.bot

import com.scalper.bot.data.HttpResult
import com.scalper.bot.data.Instrument
import com.scalper.bot.data.VenueCredentials
import com.scalper.bot.trading.DirectExchange
import com.scalper.bot.trading.DirectHttp
import com.scalper.bot.trading.DirectOrder
import com.scalper.bot.trading.DirectStatus
import com.scalper.bot.trading.EntryStopPolicy
import com.scalper.bot.trading.ExchangePositions
import com.scalper.bot.trading.OrderLookup
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class DirectExchangeTest {
    private class FakeHttp(vararg replies: Any) : DirectHttp {
        private val queue = replies.toMutableList()
        val calls = ArrayList<Triple<String, String, String?>>()
        override suspend fun send(method: String, url: String, headers: Map<String, String>, body: String?): HttpResult {
            calls += Triple(method, url, body)
            val next = queue.removeAt(0)
            if (next is Exception) throw next
            return next as HttpResult
        }
    }

    private val creds = VenueCredentials("key", "secret", "pass")
    private val bitgetInst = Instrument("BTCUSDT", "bitget", "BTC", "USDT", 0.1, 0.001, 0.001, 100.0, 5.0, 100.0, 1.0)
    private val order = DirectOrder("test-order-0001", "BTCUSDT", "LONG", 10.0, 10, 0.45, 0.2)
    private fun ok(body: String) = HttpResult(200, body)

    private val leverageOk = "{\"code\":\"00000\",\"data\":{}}"

    @Test fun connectFailureBeforeAnythingIsSentIsNotSent() = runBlocking {
        val http = FakeHttp(ConnectException("Failed to connect to api.bitget.com"))
        val out = DirectExchange(http).placeBitget(creds, order, bitgetInst, 50000.0)
        assertEquals(DirectStatus.NOT_SENT, out.status)
        assertEquals(1, http.calls.size)
    }

    @Test fun timeoutAfterTheOrderWasSentIsAmbiguousAndNeverRetried() = runBlocking {
        val http = FakeHttp(ok(leverageOk), SocketTimeoutException("timeout"))
        val out = DirectExchange(http).placeBitget(creds, order, bitgetInst, 50000.0)
        assertEquals(DirectStatus.AMBIGUOUS, out.status)
        assertEquals(2, http.calls.size)
    }

    @Test fun exchangeRefusalIsRejected() = runBlocking {
        val http = FakeHttp(ok(leverageOk), ok("{\"code\":\"40762\",\"msg\":\"balance\"}"))
        val out = DirectExchange(http).placeBitget(creds, order, bitgetInst, 50000.0)
        assertEquals(DirectStatus.REJECTED, out.status)
        assertTrue(out.message.contains("40762"))
    }

    @Test fun smallRequestedCapitalIsRaisedToTheBitgetMinimumLotAndSubmitted() = runBlocking {
        val http = FakeHttp(
            ok(leverageOk),
            ok("""{"code":"00000","data":{"orderId":"77","clientOid":"test-order-0001"}}""")
        )
        val out = DirectExchange(http).placeBitget(creds, order.copy(capitalUsd = 0.01), bitgetInst, 50000.0)
        assertEquals(DirectStatus.ACCEPTED, out.status)
        assertEquals(2, http.calls.size)
        val body = JSONObject(http.calls[1].third!!)
        assertEquals("0.001", body.getString("size"))
    }

    @Test fun otherVenuesAreRefusedWithoutAnyRequest() = runBlocking {
        val http = FakeHttp()
        assertEquals(DirectStatus.REJECTED, DirectExchange(http).place("bybit", creds, order, bitgetInst, 50000.0).status)
        assertTrue(DirectExchange(http).lookupOrder("bybit", creds, "BTCUSDT", "test-order-0001") is OrderLookup.Unknown)
        assertTrue(http.calls.isEmpty())
    }

    @Test fun futuresBalanceIsReadFromTheUsdtAccountOnly() = runBlocking {
        val body = "{\"code\":\"00000\",\"data\":[{\"marginCoin\":\"USDT\",\"accountEquity\":\"25.5\",\"available\":\"20\"}]}"
        val balance = DirectExchange(FakeHttp(ok(body))).futuresBalance(creds)!!
        assertEquals(25.5, balance.equityUsdt, 1e-9)
        assertEquals(20.0, balance.availableUsdt, 1e-9)
        assertNull(DirectExchange(FakeHttp(ok("{\"code\":\"40009\"}"))).futuresBalance(creds))
        assertNull(DirectExchange(FakeHttp(UnknownHostException("x"))).futuresBalance(creds))
    }

    @Test fun bitgetHappyPathUsesPresetExits() = runBlocking {
        val http = FakeHttp(ok("{\"code\":\"00000\",\"data\":{}}"), ok("{\"code\":\"00000\",\"data\":{\"orderId\":\"77\",\"clientOid\":\"test-order-0001\"}}"))
        val out = DirectExchange(http).placeBitget(creds, order, bitgetInst, 50000.0)
        assertEquals(DirectStatus.ACCEPTED, out.status)
        assertEquals("77", out.exchangeOrderId)
        val body = JSONObject(http.calls[1].third!!)
        assertEquals("buy", body.getString("side"))
        assertEquals("50225.0", body.getString("presetStopSurplusPrice"))
        assertEquals("the entry carries a stop-loss only while stops are switched on", EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY, body.has("presetStopLossPrice"))
        if (EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) assertTrue(body.getString("presetStopLossPrice").toDouble() < 50000.0)
        assertEquals("test-order-0001", body.getString("clientOid"))
    }

    @Test fun lookupFindsByClientId() = runBlocking {
        val found = FakeHttp(ok("{\"code\":\"00000\",\"data\":{\"orderId\":\"55\",\"state\":\"filled\",\"priceAvg\":\"50000\"}}"))
        val r = DirectExchange(found).lookupOrder("bitget", creds, "BTCUSDT", "test-order-0001")
        assertEquals("55", (r as OrderLookup.Found).exchangeOrderId)
        val down = FakeHttp(UnknownHostException("x"))
        assertTrue(DirectExchange(down).lookupOrder("bitget", creds, "BTCUSDT", "test-order-0001") is OrderLookup.Unknown)
    }

    @Test fun exchangePositionParserUsesExchangeReportedSizeEntryAndProtection() {
        val body = """{"code":"00000","data":[
            {"symbol":"BTCUSDT","holdSide":"long","total":"0.012","openPriceAvg":"64000","markPrice":"64100","stopLoss":"63000","takeProfit":"66000","liquidationPrice":"59000"},
            {"symbol":"ETHUSDT","holdSide":"short","total":"0.5","openPriceAvg":"3200","markPrice":"3190","stopLoss":"","takeProfit":"3000","liquidationPrice":"3800"},
            {"symbol":"BADUSDT","holdSide":"unknown","total":"1","openPriceAvg":"10"}
        ]}"""
        val positions = ExchangePositions.fromBitget(body)!!
        assertEquals(2, positions.size)
        val long = positions.first()
        assertEquals("LONG", long.side)
        assertEquals(0.012, long.size, 1e-12)
        assertEquals(64000.0, long.entryPrice, 1e-9)
        assertEquals(769.2, long.notionalUsd, 1e-9)
        assertTrue(long.isProtected)
        val short = positions.last()
        assertEquals("SHORT", short.side)
        assertEquals(0.5, short.size, 1e-12)
        assertFalse(short.isProtected)
    }

    @Test fun malformedOrUnavailableExchangePositionPayloadIsNotTreatedAsFlat() {
        assertNull(ExchangePositions.fromBitget("not json"))
        assertNull(ExchangePositions.fromBitget("""{"code":"40012","data":[]}"""))
    }

    @Test fun onlyPreSendFailuresCountAsDefinitelyNotSent() {
        assertTrue(DirectExchange.definitelyNotSent(UnknownHostException("x")))
        assertTrue(DirectExchange.definitelyNotSent(ConnectException("x")))
        assertTrue(DirectExchange.definitelyNotSent(SocketTimeoutException("connect timed out")))
        assertFalse(DirectExchange.definitelyNotSent(SocketTimeoutException("timeout")))
        assertFalse(DirectExchange.definitelyNotSent(java.io.IOException("unexpected end of stream")))
    }
}
