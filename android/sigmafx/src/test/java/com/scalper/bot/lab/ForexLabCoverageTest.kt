package com.scalper.bot.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForexLabCoverageTest {
    @Test fun everySelectedPairTestedIsComplete() {
        val c = ForexLabCoverage.build(listOf("EURUSDUSDT", "EURUSD", "EURUSD"), setOf("EURUSDUSDT", "EURUSD"), emptyMap())
        assertTrue(c.complete)
        assertEquals(listOf("EURUSDUSDT", "EURUSD"), c.tested)
        assertEquals("Forex coverage: 2/2 selected pairs tested.", c.summary())
    }

    @Test fun skippedPairsCarryTheirReason() {
        val c = ForexLabCoverage.build(
            listOf("GBPUSDUSDT", "USDJPY", "AUDCAD"), setOf("GBPUSDUSDT"), mapOf("USDJPY" to "only 120 candles on 15m"),
        )
        assertFalse(c.complete)
        assertEquals("only 120 candles on 15m", c.skipped["USDJPY"])
        assertEquals("no candles received", c.skipped["AUDCAD"])
        assertEquals(
            "Forex coverage: 1/3 selected pairs tested. Not tested: USDJPY (only 120 candles on 15m); AUDCAD (no candles received).",
            c.summary(),
        )
    }

    @Test fun emptySelectionIsReportedNotHidden() {
        val c = ForexLabCoverage.build(emptyList(), emptySet(), emptyMap())
        assertFalse(c.complete)
        assertTrue(c.summary().contains("no forex pairs are selected"))
    }
}
