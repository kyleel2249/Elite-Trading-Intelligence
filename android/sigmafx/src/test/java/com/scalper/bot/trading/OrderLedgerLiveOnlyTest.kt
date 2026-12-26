package com.scalper.bot.trading

import org.junit.Assert.fail
import org.junit.Test

class OrderLedgerLiveOnlyTest {
    @Test fun rejectsAnyNonLiveExecutionMode() {
        for (mode in listOf("forward", "forward", "disabled", "")) {
            try {
                OrderLedger.begin(
                    symbol = "GBPUSDUSDT",
                    exchange = "bitget",
                    side = "LONG",
                    capitalUsd = 5.0,
                    leverage = 1,
                    tpPercent = 0.5,
                    slPercent = 0.0,
                    mode = mode,
                    botName = "test",
                    strategyId = null
                )
                fail("Order ledger must reject mode=$mode")
            } catch (_: IllegalArgumentException) {
                // Expected: only the Live exchange ledger is supported.
            }
        }
    }
}
