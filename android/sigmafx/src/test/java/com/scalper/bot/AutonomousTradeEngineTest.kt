package com.scalper.bot

import com.scalper.bot.engine.AutonomousTradeEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AutonomousTradeEngineTest {
    @Test fun weekendDetection() {
        assertTrue(AutonomousTradeEngine.isWeekend(LocalDate.of(2026, 12, 5)))
        assertTrue(AutonomousTradeEngine.isWeekend(LocalDate.of(2026, 12, 6)))
        assertFalse(AutonomousTradeEngine.isWeekend(LocalDate.of(2026, 12, 2)))
    }
}
