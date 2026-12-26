package com.scalper.bot

import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.risk.RiskGuard
import com.scalper.bot.risk.RiskLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RiskGuardTest {
    private val weekday = LocalDate.of(2026, 12, 2) // Wednesday
    private val saturday = LocalDate.of(2026, 12, 5)

    private fun intent(capital: Double = 10.0, lev: Int = 10, tp: Double = 0.45, sl: Double = 0.2, side: String = "LONG") =
        OrderIntent("BTCUSDT", "Bitget", side, capital, lev, tp, sl)

    @Test fun allowsValidIntentOnWeekday() {
        assertTrue(RiskGuard(today = { weekday }).evaluate(intent()).allowed)
    }

    @Test fun allowsCryptoPerpetualScalpingOnWeekends() {
        assertTrue(RiskGuard(today = { saturday }).evaluate(intent()).allowed)
    }

    @Test fun noApplicationMinimumCapitalIsApplied() {
        assertTrue(RiskGuard(today = { weekday }).evaluate(intent(capital = 0.01)).allowed)
    }

    @Test fun exchangeOwnsCapitalAndLeverageLimits() {
        val v = RiskGuard(today = { weekday }).evaluate(intent(capital = 50000.0, lev = 500))
        assertTrue(v.allowed)
    }

    @Test fun noStopDistanceOrRewardToRiskSizingGateIsApplied() {
        assertTrue(RiskGuard(today = { weekday }).evaluate(intent(tp = 0.1, sl = 0.2)).allowed)
        assertTrue(RiskGuard(today = { weekday }).evaluate(intent(tp = 5.0, sl = 3.0)).allowed)
    }

    @Test fun killSwitchBlocks() {
        val g = RiskGuard(today = { weekday })
        g.killSwitch = true
        assertFalse(g.evaluate(intent()).allowed)
    }

    @Test fun realisedLossIsRecordedButDoesNotCreateAnApplicationBudgetBlock() {
        val g = RiskGuard(today = { weekday })
        g.recordRealized(-100000.0)
        assertTrue(g.evaluate(intent()).allowed)
        assertEquals(-100000.0, g.realizedToday(), 0.0)
    }

    @Test fun defaultProfitFirstPolicyDoesNotApplyDailyDrawdownStop() {
        val g = RiskGuard(today = { weekday })
        g.recordRealized(-1_000_000.0)
        assertTrue(g.evaluate(intent()).allowed)
        assertEquals(-1_000_000.0, g.realizedToday(), 0.0)
    }

    @Test fun blocksNonFiniteTakeProfitButDoesNotRequireStopLoss() {
        val g = RiskGuard(today = { weekday })
        assertFalse(g.evaluate(intent(tp = Double.NaN)).allowed)
        assertFalse(g.evaluate(intent(tp = Double.POSITIVE_INFINITY)).allowed)
        assertTrue(g.evaluate(intent(sl = Double.NaN)).allowed)
        assertTrue(g.evaluate(intent(sl = Double.NEGATIVE_INFINITY)).allowed)
    }

    @Test fun ignoresNonFiniteRealizedPnl() {
        val g = RiskGuard(today = { weekday })
        g.recordRealized(Double.NaN)
        g.recordRealized(Double.POSITIVE_INFINITY)
        assertEquals(0.0, g.realizedToday(), 0.0)
    }

    @Test fun rejectsInvalidSide() {
        assertFalse(RiskGuard(today = { weekday }).evaluate(intent(side = "FLAT")).allowed)
    }
}
