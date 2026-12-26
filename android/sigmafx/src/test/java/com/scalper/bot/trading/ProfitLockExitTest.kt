package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfitLockExitTest {
    private fun long() = ProfitLockExit.Trade(1, 100.0, 1.0, 102.0, 20)
    private fun short() = ProfitLockExit.Trade(-1, 100.0, 1.0, 98.0, 20)

    @Test fun structuralStopIsActiveFromEntry() {
        val t = long()
        assertFalse(t.armed)
        assertNull(t.check(100.0, 100.2, 99.5))
        val hit = t.check(100.0, 100.0, 96.0)!!
        assertEquals(ProfitLockExit.REASON_STOP, hit.reason)
        assertEquals(99.0, hit.price, 1e-9)
    }

    @Test fun losingClosesNeverArmAStop() {
        val t = long()
        t.advance(99.0, 0.3); t.advance(98.0, 0.3)
        assertFalse(t.armed)
    }

    @Test fun armsAtBreakEvenThenTrailsAndNeverLoosens() {
        val t = long()
        t.advance(100.6, 0.3)
        assertTrue(t.armed)
        assertTrue(t.stop > 100.0)
        t.advance(101.5, 0.3)
        val trailed = t.stop
        assertTrue(trailed > 100.5)
        t.advance(100.9, 0.3)
        assertEquals(trailed, t.stop, 0.0)
        assertEquals(ProfitLockExit.REASON_TRAIL, t.check(100.9, 101.0, trailed - 0.01)!!.reason)
    }

    @Test fun gapThroughStopFillsAtTheOpen() {
        val t = long()
        t.advance(100.6, 0.3)
        val hit = t.check(99.5, 99.6, 99.0)!!
        assertEquals(99.5, hit.price, 0.0)
    }

    @Test fun shortMirrorsLong() {
        val t = short()
        t.advance(99.4, 0.3)
        assertTrue(t.armed && t.stop < 100.0)
        assertEquals(ProfitLockExit.REASON_TP, t.check(99.0, 99.1, 97.9)!!.reason)
    }

    @Test fun entryStopTrailsBehindTheBestCloseBeforeTheProfitLockArms() {
        val t = long()
        assertEquals(99.0, t.trailingEntryStop, 1e-9)
        t.advance(100.3, 0.3)
        assertFalse("0.3R: the profit lock is not armed yet", t.armed)
        assertEquals(99.3, t.trailingEntryStop, 1e-9)
        t.advance(99.8, 0.3)
        assertEquals("a lower close never loosens it", 99.3, t.trailingEntryStop, 1e-9)
        val hit = t.check(99.8, 99.9, 99.2)!!
        assertEquals(ProfitLockExit.REASON_STOP, hit.reason)
        assertEquals(99.3, hit.price, 1e-9)
    }

    @Test fun shortEntryStopTrailsDown() {
        val t = short()
        t.advance(99.8, 0.3)
        assertEquals(100.8, t.trailingEntryStop, 1e-9)
        assertEquals(100.8, t.check(100.2, 100.9, 100.1)!!.price, 1e-9)
    }

    @Test fun liquidationIsTheHardFloorAndBeatsTargetInTheSameBar() {
        // A structural stop beyond the liquidation price can never trigger first.
        val t = ProfitLockExit.Trade(1, 100.0, 8.0, 102.0, 20)
        val hit = t.check(100.0, 103.0, 94.0)!!
        assertEquals(ProfitLockExit.REASON_LIQ, hit.reason)
        assertEquals(95.0, hit.price, 1e-9)
    }
}
