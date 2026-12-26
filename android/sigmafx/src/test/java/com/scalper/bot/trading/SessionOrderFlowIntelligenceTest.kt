package com.scalper.bot.trading

import com.scalper.bot.data.BookEntry
import com.scalper.bot.data.OrderBook
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class SessionOrderFlowIntelligenceTest {
    @Test fun tokyoWindowClassifiesAccumulation() {
        val start = Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()
        val bars = (0 until 30).map { i ->
            val p = 100.0 + kotlin.math.sin(i / 3.0) * 0.15
            MarketCandle(start + i * 300_000L, p, p + 0.2, p - 0.2, p, 100.0)
        }
        val result = SessionAmdIntelligence.evaluate(bars, bars.last().openTime)
        assertEquals(AmdPhase.ACCUMULATION, result.phase)
        assertTrue(result.asiaHigh != null && result.asiaLow != null)
    }

    @Test fun londonOpenSweepIsManipulationUntilDisplacement() {
        val start = Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()
        val bars = (0 until 97).map { i ->
            val p = 100.0 + kotlin.math.sin(i / 5.0) * 0.1
            MarketCandle(start + i * 300_000L, p, 101.0, 99.0, p, 100.0)
        } + MarketCandle(
            Instant.parse("2026-12-02T08:05:00Z").toEpochMilli(),
            100.8, 102.0, 100.2, 100.7, 120.0
        )
        val result = SessionAmdIntelligence.evaluate(bars, bars.last().openTime)
        assertEquals(AmdPhase.MANIPULATION, result.phase)
        assertEquals("ASIA HIGH SWEPT / REJECTED", result.liquiditySweep)
        assertEquals(SetupDirection.SHORT, result.direction)
    }

    @Test fun orderBookCalculatesDepthSpreadAndDirectionalPressure() {
        val book = OrderBook(
            bids = listOf(BookEntry(99.99, 100.0), BookEntry(99.98, 80.0)),
            asks = listOf(BookEntry(100.01, 10.0), BookEntry(100.02, 10.0))
        )
        val result = OrderBookStrategy.evaluate(book, 100.0)
        assertTrue(result.executable)
        assertEquals(SetupDirection.LONG, result.direction)
        assertTrue(result.depthUsd > 0.0)
        assertFalse(OrderBookStrategy.conflicts(result, SetupDirection.LONG))
        assertTrue(OrderBookStrategy.conflicts(result, SetupDirection.SHORT))
    }

    @Test fun missingOrCrossedBookFailsClosed() {
        assertFalse(OrderBookStrategy.evaluate(null).executable)
        val crossed = OrderBook(listOf(BookEntry(101.0, 10.0)), listOf(BookEntry(100.0, 10.0)))
        assertFalse(OrderBookStrategy.evaluate(crossed).executable)
    }
}
