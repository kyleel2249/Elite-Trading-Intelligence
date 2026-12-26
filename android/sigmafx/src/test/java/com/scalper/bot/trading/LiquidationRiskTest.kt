package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidationRiskTest {
    @Test fun estimateFollowsTheIsolatedMarginRule() {
        assertEquals(90.0, LiquidationRisk.estimate("LONG", 100.0, 10)!!, 1e-9)
        assertEquals(110.0, LiquidationRisk.estimate("SHORT", 100.0, 10)!!, 1e-9)
        assertNull(LiquidationRisk.estimate("LONG", 100.0, 1))
    }

    @Test fun exchangePriceIsPreferredAndDistanceIsMeasuredFromTheMark() {
        val v = LiquidationRisk.view("LONG", 100.0, 98.0, 10, reported = 91.0)!!
        assertTrue(v.reported)
        assertEquals(91.0, v.price, 1e-9)
        assertEquals((98.0 - 91.0) / 98.0 * 100.0, v.distancePct, 1e-9)
        assertEquals(LiquidationRisk.Level.SAFE, v.level)
    }

    @Test fun levelsRiseAsThePriceNearsLiquidation() {
        assertEquals(LiquidationRisk.Level.WARN, LiquidationRisk.view("LONG", 100.0, 94.5, 10)!!.level)
        assertEquals(LiquidationRisk.Level.DANGER, LiquidationRisk.view("LONG", 100.0, 91.5, 10)!!.level)
        assertEquals(LiquidationRisk.Level.DANGER, LiquidationRisk.view("SHORT", 100.0, 108.5, 10)!!.level)
        assertEquals(LiquidationRisk.Level.SAFE, LiquidationRisk.view("SHORT", 100.0, 99.0, 10)!!.level)
    }

    @Test fun aStopBeyondLiquidationIsFlagged() {
        assertTrue(LiquidationRisk.stopBeyondLiquidation("LONG", 89.0, 90.0))
        assertFalse(LiquidationRisk.stopBeyondLiquidation("LONG", 95.0, 90.0))
        assertTrue(LiquidationRisk.stopBeyondLiquidation("SHORT", 111.0, 110.0))
        assertFalse(LiquidationRisk.stopBeyondLiquidation("LONG", null, 90.0))
    }

    @Test fun botsCannotOpenWithTheStopNextToLiquidation() {
        assertNotNull(LiquidationRisk.entryRefusal(9.0, 10))
        assertNull(LiquidationRisk.entryRefusal(5.0, 10))
        assertNull(LiquidationRisk.entryRefusal(50.0, 1))
    }

    @Test fun alertsOncePerDangerEpisode() {
        assertTrue(LiquidationRisk.shouldAlert("a", LiquidationRisk.Level.DANGER))
        assertFalse(LiquidationRisk.shouldAlert("a", LiquidationRisk.Level.DANGER))
        assertFalse(LiquidationRisk.shouldAlert("a", LiquidationRisk.Level.WARN))
        assertFalse(LiquidationRisk.shouldAlert("a", LiquidationRisk.Level.DANGER))
        LiquidationRisk.shouldAlert("a", LiquidationRisk.Level.SAFE)
        assertTrue(LiquidationRisk.shouldAlert("a", LiquidationRisk.Level.DANGER))
    }
}
