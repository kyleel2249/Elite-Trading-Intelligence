package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenPositionPnlTest {
    @Test fun liveNetFollowsTheCurrentPrice() {
        val cost = 1000.0 * 1.25 * TakeProfitLadder.ROUND_TRIP_PCT / 100.0
        val long = OpenPositionPnl.live("LONG", 1000.0, 1.25, 1.26)!!
        assertEquals(10.0, long.grossUsd, 1e-9)
        assertEquals(10.0 - cost, long.netUsd, 1e-9)
        val short = OpenPositionPnl.live("SHORT", 1000.0, 1.25, 1.26)!!
        assertEquals(-10.0 - cost, short.netUsd, 1e-9)
    }

    @Test fun noPriceOrSizeGivesNoFigure() {
        assertNull(OpenPositionPnl.live("LONG", 0.0, 1.25, 1.26))
        assertNull(OpenPositionPnl.live("LONG", 1000.0, 1.25, Double.NaN))
    }
}
