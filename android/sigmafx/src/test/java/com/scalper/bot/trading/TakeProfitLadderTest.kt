package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeProfitLadderTest {
    @Test fun levelsComeInOrderAndTheLastIsLeftToTheTarget() {
        assertNull(TakeProfitLadder.due(0.4, 2.0, 4, 0))
        assertEquals(1, TakeProfitLadder.due(0.5, 2.0, 4, 0))
        assertEquals(2, TakeProfitLadder.due(1.1, 2.0, 4, 1))
        assertEquals(3, TakeProfitLadder.due(1.6, 2.0, 4, 2))
        assertNull(TakeProfitLadder.due(2.5, 2.0, 4, 3))
        assertNull("one level means a single take-profit", TakeProfitLadder.due(2.5, 2.0, 1, 0))
        assertNull("a level inside the fee band is not profit", TakeProfitLadder.due(0.11, 0.4, 4, 0))
    }

    @Test fun equalPartsLeaveATradableRemainder() {
        assertEquals(1.0, TakeProfitLadder.quantity(4.0, 4.0, 4, 0.1, 0.1)!!, 1e-9)
        assertNull(TakeProfitLadder.quantity(0.2, 0.2, 4, 0.1, 0.1))
        assertNull(TakeProfitLadder.quantity(4.0, 1.0, 4, 0.1, 0.1))
    }

    @Test fun everyLockStopIsInProfit() {
        for (side in listOf("LONG", "SHORT")) for (level in 1..3) {
            val stop = TakeProfitLadder.lockStop(side, 100.0, 2.0, 4, level)
            assertTrue(EntryStopPolicy.isProfitLock(side, 100.0, stop))
        }
        assertEquals(100.5, TakeProfitLadder.lockStop("LONG", 100.0, 2.0, 4, 2), 1e-9)
        assertEquals(99.0, TakeProfitLadder.lockStop("SHORT", 100.0, 2.0, 4, 3), 1e-9)
    }

    @Test fun timeExitNeedsProfitAfterFees() {
        assertFalse(TakeProfitLadder.timeExitDue(1L, 10_001L, 10_000L, -1.0))
        assertFalse(TakeProfitLadder.timeExitDue(1L, 10_001L, 10_000L, 0.19))
        assertTrue(TakeProfitLadder.timeExitDue(1L, 10_001L, 10_000L, 0.3))
        assertFalse(TakeProfitLadder.timeExitDue(1L, 5_000L, 10_000L, 5.0))
        assertFalse(TakeProfitLadder.timeExitDue(0L, 10_001L, 10_000L, 5.0))
    }

    @Test fun invalidationIsACloseBackThroughTheLevel() {
        assertTrue(TakeProfitLadder.invalidated("LONG", 99.9, 100.0))
        assertFalse(TakeProfitLadder.invalidated("LONG", 100.1, 100.0))
        assertTrue(TakeProfitLadder.invalidated("SHORT", 100.1, 100.0))
        assertFalse(TakeProfitLadder.invalidated("LONG", 99.0, null))
    }

    @Test fun maximumHoldFollowsTheStrategy() {
        assertEquals(TradingDept.DAY.maxHoldMs, TakeProfitLadder.maxHoldMs("FXBR:EURUSD"))
        assertNull(TakeProfitLadder.maxHoldMs(null))
    }

    @Test fun breakEvenCoversFeesSlippageSpreadAndFunding() {
        val allIn = TakeProfitLadder.FEE_ROUND_TRIP_PCT + TakeProfitLadder.SLIPPAGE_ROUND_TRIP_PCT +
            TakeProfitLadder.SPREAD_PCT + TakeProfitLadder.FUNDING_BUFFER_PCT
        assertEquals(allIn, TakeProfitLadder.ROUND_TRIP_PCT, 1e-12)
        assertTrue(TakeProfitLadder.BREAKEVEN_PCT > allIn)
        assertTrue(TakeProfitLadder.lockStop("LONG", 100.0, 2.0, 4, 1) > 100.0 * (1 + allIn / 100.0))
        assertTrue(TakeProfitLadder.lockStop("SHORT", 100.0, 2.0, 4, 1) < 100.0 * (1 - allIn / 100.0))
    }

    @Test fun simulatedLadderBanksPartialsAndNeverLosesAfterTp1() {
        // Long, 2% target, 4 levels: TP1 at +0.5%. Bar 1 reaches it, then price falls back through the lock stop.
        val t = ProfitLockExit.Trade(1, 100.0, 1.0, 102.0, 20, levels = 4)
        assertNull(t.check(100.0, 100.6, 99.9))
        assertEquals(1, t.taken)
        t.advance(100.4, 0.1)
        val hit = t.check(100.3, 100.4, 99.0)!!
        assertEquals(ProfitLockExit.REASON_TRAIL, hit.reason)
        assertTrue("net of all-in costs this exit is not a loss", t.grossPct(hit.price, 0.0) - TakeProfitLadder.FEE_ROUND_TRIP_PCT > 0.0)
    }
}
