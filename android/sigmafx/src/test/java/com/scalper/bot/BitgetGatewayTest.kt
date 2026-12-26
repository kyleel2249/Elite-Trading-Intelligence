package com.scalper.bot

import com.scalper.bot.accounting.BitgetHistoryParsers
import com.scalper.bot.data.HttpResult
import com.scalper.bot.data.VenueCredentials
import com.scalper.bot.trading.BalanceRead
import com.scalper.bot.trading.BitgetGateway
import com.scalper.bot.trading.ClosedPositions
import com.scalper.bot.trading.DirectExchange
import com.scalper.bot.trading.DirectHttp
import com.scalper.bot.trading.DirectStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.SocketTimeoutException

class BitgetGatewayTest {
    private class Router(val route: (String, String) -> Any) : DirectHttp {
        val calls = ArrayList<Triple<String, String, String?>>()
        val stamps = ArrayList<String?>()
        override suspend fun send(method: String, url: String, headers: Map<String, String>, body: String?): HttpResult {
            val path = url.removePrefix("https://api.bitget.com")
            calls += Triple(method, path, body)
            stamps += headers["ACCESS-TIMESTAMP"]
            val next = route(method, path)
            if (next is Exception) throw next
            return next as HttpResult
        }
    }

    private val creds = VenueCredentials("key", "secret", "pass")
    private val now = 1_800_000_000_000L
    private fun ok(data: String) = HttpResult(200, "{\"code\":\"00000\",\"data\":$data}")
    private val refused = HttpResult(400, "{\"code\":\"40085\",\"msg\":\"You are in Unified Account mode\"}")
    private val assets = ok("{\"accountEquity\":\"130\",\"usdtEquity\":\"129.5\",\"usdtUnrealisedPnl\":\"1.5\",\"assets\":[{\"coin\":\"USDT\",\"equity\":\"100.5\",\"available\":\"80\",\"locked\":\"0\"}]}")

    private fun unified(extra: (String, String) -> Any? = { _, _ -> null }) = Router { m, p ->
        extra(m, p) ?: when {
            p.startsWith("/api/v2/mix/") && !p.startsWith("/api/v2/mix/market") -> refused
            p.startsWith("/api/v3/account/assets") -> assets
            p.startsWith("/api/v3/account/settings") -> ok("{\"holdMode\":\"hedge_mode\"}")
            else -> ok("{}")
        }
    }

    private fun gateway(http: DirectHttp) = BitgetGateway(http, creds) { now }

    @Before fun forget() = BitgetGateway.reset()
    @After fun forgetAfter() = BitgetGateway.reset()

    @Test fun unifiedAccountBalanceIsReadFromV3() = runBlocking {
        val http = unified()
        val read = DirectExchange(http, { now }).readBalance(creds) as BalanceRead.Ok
        assertEquals(129.5, read.balance.equityUsdt, 1e-9)
        assertEquals(80.0, read.balance.availableUsdt, 1e-9)
        assertTrue(read.balance.unified)
        DirectExchange(http, { now }).readBalance(creds)
        // The account type is learned once; the Classic path is not tried again.
        assertEquals(1, http.calls.count { it.second.startsWith("/api/v2/") })
    }

    @Test fun ledgerAccountUsesTheUsdtCoinNotTheWholePortfolio() = runBlocking {
        val reply = gateway(unified()).send("GET", "/api/v2/mix/account/accounts?productType=USDT-FUTURES")
        val account = BitgetHistoryParsers.parseAccount(reply.body, now)!!
        assertEquals(100.5, account.accountEquity, 1e-9)
        assertEquals(99.0, account.walletBalance, 1e-9)
    }

    @Test fun anAccountHoldingNoUsdtIsZeroNotAFailure() = runBlocking {
        val http = unified { _, p -> if (p.startsWith("/api/v3/account/assets")) ok("{\"usdtEquity\":\"0\",\"assets\":[]}") else null }
        val read = DirectExchange(http, { now }).readBalance(creds) as BalanceRead.Ok
        assertEquals(0.0, read.balance.equityUsdt, 1e-9)
    }

    @Test fun moneyInTheFundingWalletIsReported() = runBlocking {
        val http = unified { _, p -> if (p.startsWith("/api/v3/account/funding-assets")) ok("[{\"coin\":\"USDT\",\"available\":\"42.5\"}]") else null }
        val exchange = DirectExchange(http, { now })
        exchange.readBalance(creds)
        val idle = exchange.idleUsdt(creds)!!
        assertEquals("Funding", idle.name)
        assertEquals(42.5, idle.availableUsdt, 1e-9)
    }

    @Test fun aRefusalIsExplainedInsteadOfHidden() = runBlocking {
        val http = Router { _, _ -> HttpResult(400, "{\"code\":\"40018\",\"msg\":\"Invalid IP\"}") }
        val read = DirectExchange(http, { now }).readBalance(creds) as BalanceRead.Failed
        assertTrue(read.message, read.message.contains("40018") && read.message.contains("allowlist"))
    }

    @Test fun aWrongPhoneClockIsCorrectedFromBitgetTime() = runBlocking {
        var tries = 0
        val http = Router { _, p ->
            when {
                p.startsWith("/api/v2/public/time") -> ok("{\"serverTime\":\"${now + 90_000}\"}")
                ++tries == 1 -> HttpResult(400, "{\"code\":\"40008\"}")
                else -> ok("[{\"marginCoin\":\"USDT\",\"accountEquity\":\"5\",\"available\":\"5\"}]")
            }
        }
        val read = DirectExchange(http, { now }).readBalance(creds) as BalanceRead.Ok
        assertEquals(5.0, read.balance.equityUsdt, 1e-9)
        assertEquals((now + 90_000).toString(), http.stamps.last())
    }

    @Test fun ordersAreTranslatedAndAFailedSettingsReadSendsNothing() = runBlocking {
        val body = "{\"symbol\":\"BTCUSDT\",\"side\":\"buy\",\"tradeSide\":\"close\",\"size\":\"1\",\"orderType\":\"market\",\"clientOid\":\"abcdefgh\"}"
        val good = unified()
        gateway(good).send("POST", "/api/v2/mix/order/place-order", body)
        val sent = JSONObject(good.calls.last().third!!)
        assertEquals("/api/v3/trade/place-order", good.calls.last().second)
        assertEquals("sell", sent.getString("side"))
        assertEquals("long", sent.getString("posSide"))

        BitgetGateway.reset()
        val bad = unified { _, p -> if (p.startsWith("/api/v3/account/settings")) SocketTimeoutException("read timed out") else null }
        val reply = gateway(bad).send("POST", "/api/v2/mix/order/place-order", body)
        assertEquals("not_sent", JSONObject(reply.body).getString("code"))
        assertTrue(bad.calls.none { it.second == "/api/v3/trade/place-order" })
    }

    @Test fun leverageRefusedForAUnifiedKeyIsRetriedOnV3() = runBlocking {
        val http = unified()
        val reply = gateway(http).send("POST", "/api/v2/mix/account/set-leverage", "{\"symbol\":\"BTCUSDT\",\"leverage\":\"10\"}")
        assertEquals("00000", JSONObject(reply.body).getString("code"))
        assertEquals("/api/v3/account/set-leverage", http.calls.last().second)
    }

    @Test fun unifiedFillsFeedTheLedgerWithClassicSigns() = runBlocking {
        val http = unified { _, p ->
            if (p.startsWith("/api/v3/trade/fills")) ok("{\"list\":[{\"execId\":\"e1\",\"orderId\":\"o1\",\"symbol\":\"BTCUSDT\",\"side\":\"sell\",\"tradeSide\":\"close\",\"execPrice\":\"100\",\"execQty\":\"2\",\"execPnl\":\"3\",\"createdTime\":\"${now - 1000}\",\"feeDetail\":[{\"feeCoin\":\"USDT\",\"fee\":\"0.12\"}]}],\"cursor\":\"c1\"}") else null
        }
        val reply = gateway(http).send("GET", "/api/v2/mix/order/fill-history?productType=USDT-FUTURES&startTime=${now - 5000}&endTime=$now&limit=100")
        val page = BitgetHistoryParsers.parseFills(reply.body)!!
        val fill = page.items.single()
        assertEquals("c1", page.endId)
        assertEquals("LONG", fill.positionSide)
        assertEquals(true, fill.closes)
        assertEquals(0.12, fill.fee, 1e-9)
        assertEquals(3.0, fill.profit, 1e-9)
    }

    @Test fun emptyUnifiedFillHistoryIsAnEmptyPage() = runBlocking {
        val http = unified { _, p -> if (p.startsWith("/api/v3/trade/fills")) ok("{\"list\":null}") else null }
        val reply = gateway(http).send("GET", "/api/v2/mix/order/fill-history?startTime=${now - 5000}&endTime=$now")
        assertTrue(BitgetHistoryParsers.parseFills(reply.body)!!.items.isEmpty())
    }

    @Test fun billsIncludeFuturesRecordsThenTransfers() = runBlocking {
        val http = unified { _, p ->
            when {
                p.startsWith("/api/v3/account/financial-records?category=USDT-FUTURES") ->
                    ok("{\"list\":[{\"id\":\"b1\",\"type\":\"CONTRACT_MAIN_SETTLE_FEE_USER_OUT\",\"amount\":\"0.5\",\"coin\":\"USDT\",\"ts\":\"${now - 10}\"}],\"cursor\":\"\"}")
                p.startsWith("/api/v3/account/financial-records?category=OTHER") ->
                    ok("{\"list\":[{\"id\":\"b2\",\"type\":\"TRANSFER_IN\",\"amount\":\"50\",\"coin\":\"USDT\",\"ts\":\"${now - 20}\"},{\"id\":\"b3\",\"type\":\"SOMETHING\",\"amount\":\"9\",\"ts\":\"${now}\"}],\"cursor\":\"\"}")
                else -> null
            }
        }
        val reply = gateway(http).send("GET", "/api/v2/mix/account/bill?productType=USDT-FUTURES&coin=USDT&startTime=${now - 5000}&endTime=$now&limit=100")
        val bills = BitgetHistoryParsers.parseBills(reply.body)!!.items
        assertEquals(listOf("b1", "b2"), bills.map { it.billId })
        assertEquals(-0.5, bills[0].amount, 1e-9)
        assertEquals(50.0, bills[1].amount, 1e-9)
    }

    @Test fun unifiedClosedPositionsKeepNetProfit() = runBlocking {
        val http = unified { _, p ->
            if (p.startsWith("/api/v3/position/history-position")) ok("{\"list\":[{\"symbol\":\"BTCUSDT\",\"posSide\":\"long\",\"openPriceAvg\":\"100\",\"closePriceAvg\":\"110\",\"cumRealisedPnl\":\"10\",\"netProfit\":\"9.8\",\"createdTime\":\"1\",\"updatedTime\":\"2\"}]}") else null
        }
        val reply = gateway(http).send("GET", "/api/v2/mix/position/history-position?productType=USDT-FUTURES&symbol=BTCUSDT&startTime=${now - 1000}&limit=20")
        val closed = ClosedPositions.parseBitget(reply.body)!!.single()
        assertEquals(9.8, closed.realized, 1e-9)
    }

    @Test fun aRejectedUnifiedOrderStaysRejected() = runBlocking {
        val http = unified { _, p -> if (p == "/api/v3/account/set-leverage") HttpResult(400, "{\"code\":\"40014\"}") else null }
        val inst = com.scalper.bot.data.Instrument("BTCUSDT", "bitget", "BTC", "USDT", 0.1, 0.001, 0.001, 100.0, 5.0, 100.0, 1.0)
        val out = DirectExchange(http, { now }).placeBitget(creds, com.scalper.bot.trading.DirectOrder("test-order-0001", "BTCUSDT", "LONG", 10.0, 10, 0.45, 0.2), inst, 50000.0)
        assertEquals(DirectStatus.REJECTED, out.status)
        assertNotNull(out.message)
    }
}
