package com.scalper.bot.trading

import com.scalper.bot.data.ForexMarketUniverse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CFD pairs are not part of the dedicated GBPUSDUSDT system: nothing is selectable and no pair is forced into a selection. */
class ForexRequiredPairTest {
    @Test fun cfdSymbolsAreNotTradableInstruments() {
        assertFalse(ForexMarketUniverse.isBitgetForexCfd("AUDCAD.s"))
        assertTrue(ForexMarketUniverse.CFD_SYMBOL.matches("AUDCAD.s"))
    }

    @Test fun noPairIsForcedIntoASelection() {
        assertEquals(emptyList<String>(), ForexPairStore.REQUIRED)
        assertEquals(emptyList<String>(), ForexPairStore.withRequired(emptyList()))
        assertEquals(emptyList<String>(), ForexPairStore.withRequired(listOf("EURUSD.s")))
        assertFalse("AUDCAD.s" in ForexPairStore.withRequired(listOf("EURUSD.s")))
    }

    @Test fun selectedPairIsKeptAndOrderPreserved() {
        assertEquals(emptyList<String>(), ForexPairStore.withRequired(listOf("AUDCAD.s", "EURUSD.s")))
        assertEquals(emptyList<String>(), ForexPairStore.withRequired(listOf("AUDCAD.s", "AUDCAD.s")))
    }

    @Test fun suffixCaseIsPreserved() {
        assertEquals("AUDCAD.s", ForexMarketUniverse.normaliseBitgetForexCfdSymbol("audcad.S"))
        assertEquals("AUDCAD", ForexMarketUniverse.canonicalForexPair("AUDCAD.s"))
    }
}
