package com.scalper.bot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** CFD instruments are fully retired; no CFD is displayed or eligible for a new order. */
class ForexCfdCatalogueTest {
    @Test fun everyForexCfdIsExcluded() {
        for (s in listOf("EURJPY.s", "EURGBP.s", "AUDCAD.s", "GBPNZD", "CHFJPY.pro", "USDSGD.s", "USDGHS.s", "EURCNH.s", "GBPUSD.s"))
            assertFalse(s, ForexMarketUniverse.isBitgetForexCfd(s))
    }

    @Test fun cfdSymbolParsingCannotReenableCfdTrading() {
        assertEquals("EURJPY.s", ForexMarketUniverse.normaliseBitgetForexCfdSymbol("eurjpy.S"))
        assertEquals("EURJPY.pro", ForexMarketUniverse.normaliseBitgetForexCfdSymbol("EURJPY.PRO"))
        assertFalse(ForexMarketUniverse.isBitgetForexCfd("EURJPY.pro"))
    }
}
