package com.sigmael.bot.domain

import com.sigmael.bot.domain.intel.IntelFeed
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountAssetsTest {
    private fun ok(data: String) = HttpReply(200, """{"code":"00000","data":$data}""")

    @Test
    fun holdingsDropEmptyRowsAndSortByValue() {
        val rows = JSONArray("""[{"coin":"usdt","equity":"5","available":"4","usdValue":"5"},{"coin":"BTC","balance":"1","usdValue":"90000"},{"coin":"X","equity":"0"}]""")
        assertEquals(listOf("BTC", "USDT"), AccountParsers.holdings(rows).map { it.coin })
    }

    @Test
    fun closedPositionsKeepBitgetsNetAndGroupByPair() {
        val rows = JSONArray(
            """[{"symbol":"XAUUSDT","posSide":"long","netProfit":"2.5","openFeeTotal":"-0.1","closeFeeTotal":"-0.2","updatedTime":"2"},
                {"symbol":"XAUUSDT","posSide":"short","netProfit":"-1","updatedTime":"5"}]"""
        )
        val closed = AccountParsers.closed(rows)
        assertEquals(5L, closed.first().closedAtMillis)
        val pair = AccountParsers.byPair(closed).single()
        assertEquals(2, pair.trades)
        assertEquals(1, pair.wins)
        assertEquals(1.5, pair.net, 1e-9)
        assertEquals(-0.3, pair.fees, 1e-9)
    }

    @Test
    fun overviewReportsARefusedSectionWithoutLosingTheOthers() {
        val api = BitgetDirect(BitgetKeys("k", "s", "p"), transport = BitgetTransport { method, url, _, _ ->
            assertEquals("GET", method)
            when {
                url.endsWith("/public/time") -> ok("""{"serverTime":"1000"}""")
                url.contains("/earn/") -> HttpReply(400, """{"code":"40014","msg":"Incorrect permissions"}""")
                url.contains("/account/assets") -> ok("""{"usdtEquity":"12","assets":[{"coin":"USDT","equity":"12","available":"10"}]}""")
                url.contains("funding-assets") -> ok("""[{"coin":"USDT","balance":"3","available":"3"}]""")
                url.contains("history-position") -> ok("""{"list":[],"cursor":""}""")
                else -> ok("""{"list":[]}""")
            }
        }, now = { 1000L })
        val overview = api.overview()
        assertEquals(12.0, overview.futures.value!!.equityUsdt!!, 1e-9)
        assertEquals(3.0, overview.funding.value!!.single().total, 1e-9)
        assertNull(overview.earn.value)
        assertTrue(overview.earn.problem!!.contains("40014"))
        assertTrue(overview.closed.value!!.isEmpty())
    }

    @Test
    fun intelFeedDropsTheFormingCandle() {
        val feed = IntelFeed(
            BitgetTransport { _, _, _, _ -> ok("""[["0","1","2","0.5","1.5","10"],["300000","1.5","2","1","1.8","10"]]""") },
            now = { 400_000L }
        )
        assertEquals(listOf(0L), feed.candles("XAUUSDT", "5m", 2).map { it.openedAtMillis })
    }
}
