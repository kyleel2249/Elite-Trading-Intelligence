package com.scalper.bot.trading

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ManualClosePolicyTest {
    private fun entry(state: OrderState = OrderState.CONFIRMED, mode: String = "live", exchange: String = "bitget") = LedgerEntry(
        clientOrderId = "order-12345678", exchange = exchange, symbol = "GBPUSDUSDT", side = "LONG", capitalUsd = 10.0,
        leverage = 20, tpPercent = 0.45, slPercent = 0.2, mode = mode, route = "backend", state = state,
        exchangeOrderId = "1", entryPrice = 1.25, notionalUsd = 200.0, createdAt = 0L, updatedAt = 0L, note = "",
        protectionVerified = true, botName = "bot", strategyId = null, synced = true
    )

    @Test fun anOpenLivePositionCanBeClosed() {
        assertNull(ManualClosePolicy.refusal(entry(), null, 100_000L))
    }

    @Test fun nothingIsSentForAPositionThatIsNotOpenOnLive() {
        assertNotNull(ManualClosePolicy.refusal(null, null, 0L))
        assertNotNull(ManualClosePolicy.refusal(entry(state = OrderState.CLOSED), null, 0L))
        assertNotNull(ManualClosePolicy.refusal(entry(state = OrderState.AMBIGUOUS), null, 0L))
        assertNotNull(ManualClosePolicy.refusal(entry(mode = "forward"), null, 0L))
        assertNotNull(ManualClosePolicy.refusal(entry(exchange = "other"), null, 0L))
    }

    @Test fun aSecondTapDoesNotSendASecondCloseAtOnce() {
        assertNotNull(ManualClosePolicy.refusal(entry(), 100_000L, 100_000L + ManualClosePolicy.RESEND_AFTER_MS - 1))
        assertNull(ManualClosePolicy.refusal(entry(), 100_000L, 100_000L + ManualClosePolicy.RESEND_AFTER_MS))
    }
}
