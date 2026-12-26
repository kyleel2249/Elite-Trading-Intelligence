package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ForexEntryFiltersTest {
    private fun utc(day: Int, hour: Int) = ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun h1(closes: List<Double>) = Series(LongArray(closes.size) { it * 3_600_000L }, DoubleArray(closes.size) { closes[it] },
        DoubleArray(closes.size) { closes[it] + 0.0005 }, DoubleArray(closes.size) { closes[it] - 0.0005 }, closes.toDoubleArray(), DoubleArray(closes.size) { 1.0 })

    @Test fun perpetualWeekendIsNotClosed() {
        assertFalse(ForexEntryFilters.marketClosed(utc(9, 12)))   // Wednesday
        assertFalse(ForexEntryFilters.marketClosed(utc(11, 10)))  // Friday morning
        assertFalse(ForexEntryFilters.marketClosed(utc(11, 22)))   // Friday 22:00
        assertFalse(ForexEntryFilters.marketClosed(utc(12, 3)))    // Saturday
        assertFalse(ForexEntryFilters.marketClosed(utc(13, 21)))   // Sunday before 22:00
        assertFalse(ForexEntryFilters.marketClosed(utc(13, 22)))
    }

    @Test fun failedBreakIsDetectedOnlyAfterTheBreakoutCandle() {
        val ok = h1(listOf(1.10, 1.11, 1.12, 1.121, 1.122))
        assertFalse(ForexEntryFilters.failedBreak(ok, 2, 1.115, 1, 0.002))
        val failed = h1(listOf(1.10, 1.11, 1.12, 1.121, 1.110))
        assertTrue(ForexEntryFilters.failedBreak(failed, 2, 1.115, 1, 0.002))
        // short side mirror
        val shortFailed = h1(listOf(1.20, 1.19, 1.18, 1.185, 1.195))
        assertTrue(ForexEntryFilters.failedBreak(shortFailed, 2, 1.185, -1, 0.002))
    }

    @Test fun chasingIsMeasuredFromTheBrokenZone() {
        assertFalse(ForexEntryFilters.chasing(1.1005, 1.1000, 1, 0.001))
        assertTrue(ForexEntryFilters.chasing(1.1010, 1.1000, 1, 0.001))
        assertTrue(ForexEntryFilters.chasing(1.0990, 1.1000, -1, 0.001))
    }

    @Test fun structureRefusalOrdersMarketThenBreakThenChase() {
        val ok = h1(listOf(1.10, 1.11, 1.12, 1.121, 1.122))
        assertNull(ForexEntryFilters.structureRefusal(ok, 2, 1.115, 1, 0.002, 1.1165, utc(9, 12)))
        assertNull(ForexEntryFilters.structureRefusal(ok, 2, 1.115, 1, 0.002, 1.1165, utc(12, 12)))
        assertTrue(ForexEntryFilters.structureRefusal(ok, 2, 1.115, 1, 0.002, 1.130, utc(9, 12))!!.contains("chasing"))
    }

    @Test fun currenciesComeFromEveryNamingForm() {
        assertEquals(setOf("GBP", "USD"), ForexEntryFilters.currencies("GBPUSDT"))
        assertEquals(setOf("GBP", "USD"), ForexEntryFilters.currencies("GBPUSDUSDT"))
        assertEquals(setOf("GBP", "USD"), ForexEntryFilters.currencies("gbpusd.s"))
        assertEquals(setOf("EUR", "GBP"), ForexEntryFilters.currencies("EURGBP"))
        assertEquals(setOf("USD", "JPY"), ForexEntryFilters.currencies("USDJPYUSDT"))
    }

    @Test fun usdExposureCountsDirection() {
        assertEquals(-1, ForexEntryFilters.usdDirection("GBPUSD", "LONG"))
        assertEquals(1, ForexEntryFilters.usdDirection("USDJPY", "LONG"))
        assertEquals(1, ForexEntryFilters.usdDirection("GBPUSD", "SHORT"))
        assertEquals(0, ForexEntryFilters.usdDirection("EURGBP", "LONG"))
        val open = listOf("GBPUSD" to "LONG", "EURUSD" to "LONG")
        assertNotNull(ForexEntryFilters.usdExposureRefusal(open, "AUDUSD", "LONG"))
        assertNull(ForexEntryFilters.usdExposureRefusal(open, "AUDUSD", "SHORT"))
        assertNull(ForexEntryFilters.usdExposureRefusal(open, "EURGBP", "LONG"))
    }

    @Test fun spreadMustBeMeasurableAndTight() {
        assertNotNull(ForexEntryFilters.spreadRefusal(null, 1.0))
        assertNotNull(ForexEntryFilters.spreadRefusal(1.2500, 1.2520))
        assertNull(ForexEntryFilters.spreadRefusal(1.25000, 1.25005))
    }
}
