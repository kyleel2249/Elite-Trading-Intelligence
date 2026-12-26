package com.scalper.bot.trading

import com.scalper.bot.trading.OrderConfirmation.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class OrderConfirmationTest {
    @Test
    fun onlyAFillCountsAsExecuted() {
        listOf("filled", "partially_filled").forEach { assertEquals(Verdict.FILLED, OrderConfirmation.classify(it)) }
        listOf("new", "live", "", null, "accepted").forEach { assertEquals(Verdict.WAIT, OrderConfirmation.classify(it)) }
        listOf("canceled", "cancelled", "rejected", "deactivated").forEach { assertEquals(Verdict.DEAD, OrderConfirmation.classify(it)) }
    }
}
