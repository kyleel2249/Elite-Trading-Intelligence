package com.scalper.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regression tests for immutable Live-only execution. */
class ModeSwitchGuardTest {
    @Test fun executionModeIsLiveOnlyAndLegacySimulationStateIsPurged() {
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        val source = root.resolve("com/scalper/bot/data/TradingModeStore.kt").readText()
        assertTrue(source.contains("fun current(): String = LIVE"))
        assertFalse(source.contains("fun setByUser("))
        assertTrue(source.contains("remove(LEGACY_SIM_WALLET_KEY)"))
        assertTrue(source.contains("remove(LEGACY_SIM_BALANCE_KEY)"))
    }

    @Test fun primaryTradingScreensDoNotExposeModeSwitchingOrSimulation() {
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        val screens = listOf("HomeScreen.kt", "AssetsScreen.kt", "TradeScreen.kt")
            .map { name -> root.walk().first { it.name == name }.readText() }
        screens.forEach { source ->
            assertFalse(source.contains("switchTo ="))
            assertFalse(source.contains("setByUser("))
            assertFalse(source.contains("simulated fills"))
        }
    }

}
