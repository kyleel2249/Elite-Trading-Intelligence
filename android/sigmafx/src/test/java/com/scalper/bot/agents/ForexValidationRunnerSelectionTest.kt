package com.scalper.bot.agents

import com.scalper.bot.trading.ForexPairSelection
import com.scalper.bot.trading.ForexPairStore
import org.junit.Assert.assertEquals
import org.junit.Test

class ForexValidationRunnerSelectionTest {
    @Test
    fun researchAlwaysTargetsTheDedicatedPerpetual() {
        ForexPairStore.update(ForexPairSelection(listOf("EURUSD.s"), listOf("AUDCAD.s")))
        assertEquals(listOf("GBPUSDUSDT"), ForexValidationRunner.backtestPairs())
    }

    @Test
    fun emptyLegacyCfdSelectionDoesNotDisableDedicatedPerpetualResearch() {
        ForexPairStore.update(ForexPairSelection(emptyList(), emptyList()))
        assertEquals(listOf("GBPUSDUSDT"), ForexValidationRunner.backtestPairs())
    }

    @Test
    fun legacySelectionsCannotWidenOrDuplicateTheResearchUniverse() {
        ForexPairStore.update(ForexPairSelection(listOf("EURUSD.s"), listOf("EURUSD.pro")))
        assertEquals(listOf("GBPUSDUSDT"), ForexValidationRunner.backtestPairs())
    }
}
