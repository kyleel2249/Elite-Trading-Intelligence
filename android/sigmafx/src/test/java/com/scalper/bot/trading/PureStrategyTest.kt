package com.scalper.bot.trading

import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.risk.RiskGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PureStrategyTest {
    private val wild = OrderIntent("BTCUSDT", "Bitget", "LONG", 5000.0, 125, 0.1, 10.0)

    @Test fun simulatedExecutionCannotActivateInAnyMode() {
        assertFalse(PureStrategy.isActive(true, "forward"))
        assertFalse(PureStrategy.isActive(true, "forward"))
        assertFalse(PureStrategy.isActive(true, "live"))
        assertFalse(PureStrategy.isActive(false, "forward"))
    }

    @Test fun neitherGuardAddsApplicationCapitalOrLeverageCeilings() {
        assertTrue(RiskGuard(bypass = { true }).evaluate(wild).allowed)
        assertTrue(RiskGuard().evaluate(wild).allowed)
    }

    @Test fun bypassStillRejectsNonsenseAndHonoursKillSwitch() {
        val guard = RiskGuard(bypass = { true })
        assertFalse(guard.evaluate(wild.copy(capitalUsd = Double.NaN)).allowed)
        assertFalse(guard.evaluate(wild.copy(side = "UP")).allowed)
        guard.killSwitch = true
        assertFalse(guard.evaluate(wild).allowed)
    }

    @Test fun liquidationFeesAndLossFloor() {
        assertTrue(PureStrategy.isLiquidated(-1.0, 100))
        assertFalse(PureStrategy.isLiquidated(-0.9, 100))
        assertEquals(-10.0, PureStrategy.netPnl(-25.0, 10.0, 100), 1e-9)
        assertEquals(1.0 - 10.0 * 20 * 0.0011, PureStrategy.netPnl(1.0, 10.0, 20), 1e-9)
    }

    @Test fun windowWalksTheWholeUniverse() {
        val all = listOf(1, 2, 3, 4, 5)
        assertEquals(listOf(1, 2, 3), PureStrategy.window(all, 0, 3))
        assertEquals(listOf(4, 5, 1), PureStrategy.window(all, 3, 3))
        assertEquals(emptyList<Int>(), PureStrategy.window(emptyList<Int>(), 3, 3))
    }

    @Test fun scoreboardTracksDrawdownAndRoundTrips() {
        val s = PureStats()
            .record("Cipher", listOf("ema_trend"), 10.0, 0.5, false)
            .record("Cipher", listOf("ema_trend", "vwap_bias"), -4.0, 0.5, true)
        assertEquals(2, s.total.trades)
        assertEquals(50.0, s.total.winRatePct, 1e-9)
        assertEquals(4.0, s.maxDrawdownUsd, 1e-9)
        assertEquals(2.5, s.profitFactor!!, 1e-9)
        assertEquals(1, s.liquidations)
        assertEquals(s, PureStats.decode(s.encode()))
        assertEquals(PureStats(), PureStats.decode("T\tbroken"))
    }

    @Test fun strategyIdRoundTrips() {
        assertEquals(listOf("a", "b"), PureStrategy.strategiesOf("PURE:a+b"))
    }
}
