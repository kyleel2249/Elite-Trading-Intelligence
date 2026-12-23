package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TechnicalIndicatorsTest {
    @Test
    fun smaUsesTrailingWindowAndWarmupNulls() {
        val result = TechnicalIndicators.sma(listOf(1.0, 2.0, 3.0, 4.0), 2)
        assertNull(result[0])
        assertEquals(1.5, result[1]!!, 1e-9)
        assertEquals(2.5, result[2]!!, 1e-9)
        assertEquals(3.5, result[3]!!, 1e-9)
    }

    @Test
    fun emaSeedsWithSimpleAverageThenSmooths() {
        val result = TechnicalIndicators.ema(listOf(1.0, 2.0, 3.0, 4.0), 3)
        assertNull(result[1])
        assertEquals(2.0, result[2]!!, 1e-9)
        assertEquals(3.0, result[3]!!, 1e-9)
    }

    @Test
    fun rsiHandlesOneWayRiseAndFlatMarket() {
        val rising = TechnicalIndicators.rsi((0..14).map { it.toDouble() }, 14)
        val flat = TechnicalIndicators.rsi(List(15) { 10.0 }, 14)
        assertEquals(100.0, rising[14]!!, 1e-9)
        assertEquals(50.0, flat[14]!!, 1e-9)
    }

    @Test
    fun atrUsesTrueRangeAndWilderSmoothing() {
        val bars = listOf(
            MarketBar(1, 10.0, 12.0, 9.0, 11.0, 1.0),
            MarketBar(2, 11.0, 13.0, 10.0, 12.0, 1.0),
            MarketBar(3, 12.0, 15.0, 11.0, 14.0, 1.0)
        )
        val result = TechnicalIndicators.atr(bars, 2)
        assertNull(result[0])
        assertEquals(3.0, result[1]!!, 1e-9)
        assertEquals(3.5, result[2]!!, 1e-9)
    }
}
