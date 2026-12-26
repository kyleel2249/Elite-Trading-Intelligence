package com.scalper.bot.trading

import com.scalper.bot.data.BookEntry
import com.scalper.bot.data.OrderBook
import org.junit.Assert.*
import org.junit.Test

class AdvancedIntelligenceEnginesTest {
    private fun bars(n: Int = 100) = (0 until n).map { i ->
        val close = 100.0 + i * 0.08 + kotlin.math.sin(i / 3.0) * 0.2
        MarketCandle(i * 300_000L, close - 0.05, close + 0.2, close - 0.2, close, 100.0 + (i % 7))
    }

    @Test fun liquidityMapFindsSwingPoolsAndRegimeIsClassified() {
        val b = bars()
        assertNotNull(AdvancedIntelligenceEngines.liquidity(b))
        assertNotNull(AdvancedIntelligenceEngines.regime(b))
    }

    @Test fun regimeMeasuresTrendEfficiencyFromCloseToCloseMoves() {
        fun line(step: Double) = (0 until 100).map { i ->
            val close = 200.0 + i * step
            MarketCandle(i * 300_000L, close, close + 0.05, close - 0.05, close, 100.0)
        }
        val up = AdvancedIntelligenceEngines.regime(line(0.1))!!
        assertEquals("TRENDING UP", up.regime)
        assertEquals(1.0, up.trendEfficiency, 1e-9)
        assertEquals("TRENDING DOWN", AdvancedIntelligenceEngines.regime(line(-0.1))!!.regime)
        val chop = (0 until 100).map { i ->
            val close = 200.0 + (i % 2) * 0.1
            MarketCandle(i * 300_000L, close, close + 0.05, close - 0.05, close, 100.0)
        }
        assertEquals("RANGING / ROTATIONAL", AdvancedIntelligenceEngines.regime(chop)!!.regime)
    }

    @Test fun correlationRequiresAlignedSufficientHistory() {
        val a = bars()
        assertNotNull(AdvancedIntelligenceEngines.correlation("A", a, "B", a))
        assertNull(AdvancedIntelligenceEngines.correlation("A", a.take(10), "B", a.take(10)))
    }

    @Test fun executionOptimizerRejectsInvalidBookAndScoresValidBook() {
        assertEquals(0, AdvancedIntelligenceEngines.execution(null).quality)
        val book = OrderBook(listOf(BookEntry(99.99, 1000.0)), listOf(BookEntry(100.01, 1000.0)))
        assertTrue(AdvancedIntelligenceEngines.execution(book).quality > 0)
    }

    @Test fun portfolioRiskMeasuresConcentrationAndValidationRequiresOutOfSampleData() {
        val p = AdvancedIntelligenceEngines.portfolio(listOf(
            AdvancedIntelligenceEngines.Exposure("BTCUSDT", "LONG", 800.0),
            AdvancedIntelligenceEngines.Exposure("ETHUSDT", "LONG", 200.0)
        ))
        assertEquals(80.0, p.largestSymbolSharePct, 1e-9)
        assertFalse(p.warnings.isEmpty())
        assertTrue(AdvancedIntelligenceEngines.validate(List(12) { 1.0 }).status.contains("INSUFFICIENT"))
        assertTrue(AdvancedIntelligenceEngines.validate(List(45) { 0.2 }).status.contains("OUT-OF-SAMPLE"))
    }
    @Test fun evaluatePublishesSnapshotEvenWhenMarketFeedsAreMissing() {
        val result = AdvancedIntelligenceEngines.evaluate(
            symbol = "BTCUSDT",
            exchange = "Bitget",
            candles = emptyList(),
            book = null,
            peers = emptyMap(),
            exposures = emptyList(),
            closedTradeReturnsPct = emptyList()
        )
        assertEquals("BTCUSDT", result.symbol)
        assertEquals("Bitget", result.exchange)
        assertTrue(result.updatedAt > 0L)
        assertNotNull(result.portfolio)
        assertNotNull(result.execution)
        assertNotNull(result.trend)
        assertEquals(TrendState.INSUFFICIENT_DATA, result.trend?.state)
        assertTrue(result.dataWarnings.isNotEmpty())
        assertEquals("BTCUSDT", AdvancedIntelligenceEngines.snapshot.symbol)
    }

}
