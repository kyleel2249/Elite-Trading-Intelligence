package com.scalper.bot.trading

import com.scalper.bot.engine.ActiveScalpPosition
import com.scalper.bot.engine.ScalperBotPersona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTradeSnapshotTest {
    private val position = ActiveScalpPosition(
        id = "SCALP-1", symbol = "BTCUSDT", broker = "Bitget", side = "SHORT", botName = "Cipher",
        allocatedCapitalUsd = 25.0, entryPrice = 94357.5, currentPrice = 94300.0,
        stopLossPrice = 94546.2, takeProfitPrice = 93932.9, unrealizedPnlUsd = 0.3, capitalProtected = false
    )

    @Test
    fun roundTripKeepsPositionConfigAndExitRules() {
        val config = AutoConfig(capitalUsd = 25.0, leverage = 50, tpPercent = 0.6, slPercent = 0.3, bot = ScalperBotPersona.CIPHER)
        val snap = AutoTradeSnapshot(true, config, position, 0.6, 0.3, "strat-7", 50)
        val back = AutoTradeSnapshot.fromJson(snap.toJson())
        assertNotNull(back)
        back!!
        assertTrue(back.wasRunning)
        assertEquals(position, back.position)
        assertEquals(config, back.config)
        assertEquals(0.6, back.tpPercent!!, 1e-12)
        assertEquals(0.3, back.slPercent!!, 1e-12)
        assertEquals("strat-7", back.strategyId)
        assertEquals(50, back.leverage)
    }

    @Test
    fun legacyCapitalProtectionFlagIsDisabledWhenRestoringSettings() {
        val legacy = """{"wasRunning":false,"config":{"capitalUsd":5,"leverage":20,"protectCapital":true}}"""
        val back = AutoTradeSnapshot.fromJson(legacy)!!
        assertFalse(back.config.protectCapital)
    }

    @Test
    fun idleSnapshotHasNoPosition() {
        val back = AutoTradeSnapshot.fromJson(AutoTradeSnapshot(false, AutoConfig(), null, null, null, null, null).toJson())!!
        assertFalse(back.wasRunning)
        assertNull(back.position)
        assertNull(back.tpPercent)
        assertNull(back.strategyId)
    }

    @Test
    fun corruptOrEmptyInputIsIgnored() {
        assertNull(AutoTradeSnapshot.fromJson(null))
        assertNull(AutoTradeSnapshot.fromJson(""))
        assertNull(AutoTradeSnapshot.fromJson("{not json"))
    }

    @Test
    fun positionWithNoEntryPriceIsDroppedRatherThanRestored() {
        val bad = """{"wasRunning":true,"position":{"id":"x","symbol":"BTCUSDT","broker":"Bitget","side":"LONG","allocatedCapitalUsd":1,"entryPrice":0,"currentPrice":1,"stopLossPrice":1,"takeProfitPrice":1,"unrealizedPnlUsd":0}}"""
        assertNull(AutoTradeSnapshot.fromJson(bad)!!.position)
    }

    @Test
    fun sanitizingReplacesValuesThatWouldMakeAnExitUnreachable() {
        val fixed = AutoConfig(capitalUsd = 0.2, leverage = 0, tpPercent = Double.NaN, slPercent = -1.0).sanitized()
        assertEquals(1.0, fixed.capitalUsd, 0.0)
        assertEquals(20, fixed.leverage)
        assertEquals(0.45, fixed.tpPercent, 0.0)
        assertEquals(0.20, fixed.slPercent, 0.0)
    }
}
