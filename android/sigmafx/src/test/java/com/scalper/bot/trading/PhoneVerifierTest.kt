package com.scalper.bot.trading

import com.scalper.bot.data.HttpResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PhoneVerifierTest {
    private val created = 1_000_000_000L
    private val later = created + 3_600_000L

    private fun run() = PhoneVerifier.newRun("order-0001", "GBPUSDUSDT", "LONG", created).also { r ->
        listOf("MARKET_DATA", "SIGNAL", "STRATEGY_VALIDATION", "ORDER_SUBMISSION").forEach { PhoneVerifier.set(r, it, PhoneVerifier.PASSED, null, created) }
    }

    private fun reply(data: String) = HttpResult(200, """{"code":"00000","msg":"success","data":$data}""")

    private fun bitget(state: String, filled: String, closed: Boolean, closeFill: String = "10"): suspend (String) -> HttpResult = { path ->
        when {
            "order/detail" in path -> reply("""{"orderId":"77","state":"$state","baseVolume":"$filled","priceAvg":"1.25","uTime":"$created"}""")
            "history-position" in path -> reply(if (!closed) """{"list":[]}""" else
                """{"list":[{"symbol":"GBPUSDUSDT","holdSide":"long","ctime":"$created","utime":"${created + 60_000}","closeTotalPos":"10","pnl":"2"}]}""")
            "all-position" in path -> reply("""[{"symbol":"GBPUSDUSDT","holdSide":"long","total":"10","takeProfit":"1.30"}]""")
            else -> reply("""{"fillList":[{"orderId":"77","side":"buy","tradeSide":"open","baseVolume":"10"},
                {"orderId":"78","side":"sell","tradeSide":"close","posMode":"one_way_mode","baseVolume":"$closeFill","profit":"2"}]}""")
        }
    }

    @Test
    fun acknowledgementAloneIsNotExecution() = runBlocking {
        val r = run()
        PhoneVerifier.advance(r, later, bitget("live", "0", closed = false))
        assertEquals(PhoneVerifier.PENDING, PhoneVerifier.status(r, "EXCHANGE_CONFIRMATION"))
        assertEquals("IN_PROGRESS", PhoneVerifier.outcome(r))
    }

    @Test
    fun openThenClosedPositionPassesEveryStage() = runBlocking {
        val r = run()
        PhoneVerifier.advance(r, created + 1_000, bitget("filled", "10", closed = false))
        assertEquals(PhoneVerifier.PASSED, PhoneVerifier.status(r, "POSITION_MANAGEMENT"))
        PhoneVerifier.advance(r, later, bitget("filled", "10", closed = true))
        assertEquals("VERIFIED", PhoneVerifier.outcome(r))
    }

    @Test
    fun mismatchedFillsFailReconciliation() = runBlocking {
        val r = run()
        PhoneVerifier.advance(r, later, bitget("filled", "10", closed = true, closeFill = "4"))
        assertEquals(PhoneVerifier.FAILED, PhoneVerifier.status(r, "RECONCILIATION"))
        assertEquals("FAILED", PhoneVerifier.outcome(r))
    }

    @Test
    fun aRefusedReadKeepsBitgetsReason() = runBlocking {
        val r = run()
        PhoneVerifier.advance(r, later) { HttpResult(403, "blocked") }
        val stage = PhoneVerifier.view(r).stages.first { it.stage == "EXCHANGE_CONFIRMATION" }
        assertEquals(PhoneVerifier.PENDING, stage.status)
        assertTrue(stage.reason!!.contains("403"))
    }

    @Test
    fun phoneRouteOnlyWhenEnabledBlockedAndLive() {
        assertTrue(ExecutionRouter.usesPhoneRoute(true, true, "live"))
        assertTrue(!ExecutionRouter.usesPhoneRoute(false, true, "live"))
        assertTrue(!ExecutionRouter.usesPhoneRoute(true, false, "live"))
        assertTrue(!ExecutionRouter.usesPhoneRoute(true, true, null))
    }

    @Test
    fun phoneRouteKeepsTheEntryRules() {
        val wednesday = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
        val saturday = Instant.parse("2026-12-26T10:00:00Z").toEpochMilli()
        val id = ForexMultiTimeframeBreakRetest.STRATEGY_ID
        assertNull(ExecutionRouter.phoneEntryRefusal("GBPUSDUSDT", "LONG", id, "LONDON", wednesday))
        assertNotNull(ExecutionRouter.phoneEntryRefusal("GBPUSDUSDT", "LONG", id, "LONDON", saturday))
        assertNotNull(ExecutionRouter.phoneEntryRefusal("GBPUSDUSDT", "LONG", null, "LONDON", wednesday))
        assertNotNull(ExecutionRouter.phoneEntryRefusal("BTCUSDT", "LONG", id, "LONDON", wednesday))
    }
}
