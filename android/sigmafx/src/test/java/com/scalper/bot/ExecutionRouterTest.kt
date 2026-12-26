package com.scalper.bot

import com.scalper.bot.trading.ExchangePositions
import com.scalper.bot.trading.shouldReconcileBeforeLiveEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionRouterTest {
    @Test fun liveEntryRefreshesAgingPositionReconciliationButNotAnEmptyAccount() {
        assertFalse(shouldReconcileBeforeLiveEntry(0, null, 100_000L))
        assertTrue(shouldReconcileBeforeLiveEntry(1, null, 100_000L))
        assertTrue(shouldReconcileBeforeLiveEntry(1, 40_000L, 100_000L))
        assertFalse(shouldReconcileBeforeLiveEntry(1, 60_000L, 100_000L))
        assertTrue(shouldReconcileBeforeLiveEntry(1, 110_000L, 100_000L))
    }

    @Test fun bitgetPositionsParseAndRejectErrors() {
        val body = "{\"code\":\"00000\",\"data\":[{\"symbol\":\"GBPUSDUSDT\",\"holdSide\":\"long\",\"total\":\"0.002\",\"openPriceAvg\":\"1.25000\",\"markPrice\":\"1.25010\",\"stopLoss\":null,\"takeProfit\":\"1.25225\"}]}"
        assertEquals(1, ExchangePositions.fromBitget(body)!!.size)
        assertNull(ExchangePositions.fromBitget("{\"code\":\"40009\"}"))
        assertNull(ExchangePositions.fromBitget("not json"))
    }

    @Test fun takeProfitAloneIsNotProtection() {
        val body = "{\"ok\":true,\"positions\":[{\"symbol\":\"GBPUSDUSDT\",\"side\":\"LONG\",\"size\":0.002,\"entryPrice\":1.25,\"stopLoss\":null,\"takeProfit\":1.25225,\"notionalUsd\":100}]}"
        val list = ExchangePositions.fromBackend(body)!!
        assertEquals(1, list.size)
        assertNull(list[0].stopLoss)
        assertFalse("a position without an exchange stop is unprotected", list[0].isProtected)
    }
}
