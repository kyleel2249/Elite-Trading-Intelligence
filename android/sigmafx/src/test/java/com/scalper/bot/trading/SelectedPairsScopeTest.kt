package com.scalper.bot.trading

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dedicated system analyses only the GBP/USD market and opens only its perpetual contract. */
class SelectedPairsScopeTest {
    private fun select(perpetuals: List<String>, cfds: List<String>) {
        TradingUniverse.select(PairSelection(perpetuals, perpetuals))
        ForexPairStore.update(ForexPairSelection(cfds, cfds))
    }

    @Test
    fun selectionIsPinnedToGbpUsdPerpetualEvenWhenOldPreferencesAreEmpty() {
        select(emptyList(), emptyList())
        assertTrue(TradingUniverse.symbols == listOf("GBPUSDUSDT"))
        assertTrue(SelectedPairs.all() == listOf("GBPUSDUSDT"))
        RetestAgent.values().forEach {
            assertFalse("${it.id} must not be analysed by the retired retest-agent squad", SelectedPairs.allowsRetestAgent(it))
        }
        assertTrue(TradingUniverse.selection.scalping == listOf("GBPUSDUSDT"))
        assertTrue(TradingUniverse.selection.day == listOf("GBPUSDUSDT"))
    }

    @Test
    fun oldMultiPairAndCfdPreferencesCannotWidenTheUniverse() {
        select(listOf("EURUSDUSDT", "USDJPYUSDT", "GBPUSDUSDT"), listOf("EURGBP.pro", "GBPUSD.s"))
        assertTrue(TradingUniverse.symbols == listOf("GBPUSDUSDT"))
        assertTrue(SelectedPairs.all() == listOf("GBPUSDUSDT"))
        assertFalse(SelectedPairs.allowsPair("EURGBP.pro"))
        assertFalse(SelectedPairs.allowsPair("GBPUSD.s"))
        assertTrue(SelectedPairs.allowsPair("GBPUSDUSDT"))
        assertFalse(SelectedPairs.allowsPair("GBPUSD"))
    }

    @Test
    fun tradeEligibilityRequiresTheExactPerpetualContract() {
        assertTrue(SelectedPairs.allows("GBPUSDUSDT"))
        assertFalse(SelectedPairs.allows("GBPUSDT"))
        for (symbol in listOf("GBPUSD", "GBPUSD.s", "EURUSDUSDT", "USDJPYUSDT", "BTCUSDT", "XAUTUSDT")) {
            assertFalse(symbol, SelectedPairs.allows(symbol))
        }
        assertFalse(SelectedPairs.allows(null))
        assertFalse(SelectedPairs.allows("  "))
    }
}
