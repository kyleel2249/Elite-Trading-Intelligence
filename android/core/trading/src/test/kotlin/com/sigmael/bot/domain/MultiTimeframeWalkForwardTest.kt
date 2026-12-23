package com.sigmael.bot.domain

import org.junit.Assert.*
import org.junit.Test

class MultiTimeframeWalkForwardTest {
    private fun bars(count: Int, slope: Double = 0.2): List<MarketBar> =
        (0 until count).map { i ->
            val close = 100.0 + slope * i
            MarketBar(i * 60_000L, close, close + 0.5, close - 0.5, close, 100.0)
        }

    private fun snapshot(tf: String, received: Long = 10_000_000L) =
        MarketSnapshot("BTCUSDT", tf, "bybit", bars(40), received, 60_000_000L)

    @Test fun staleSnapshotFailsClosed() {
        val stale = snapshot("4h").copy(maxAgeMillis = 1L)
        val result = MultiTimeframeEngine.evaluate(stale, snapshot("1h"), snapshot("5m"), 10_000_000L)
        assertEquals(AnalysisStatus.STALE_DATA, result.status)
        assertEquals(StrategySignal.FLAT, result.direction)
        assertFalse(result.executionEligible)
    }

    @Test fun alignedTimeframesProduceInformationalDirectionalResult() {
        val result = MultiTimeframeEngine.evaluate(snapshot("4h"), snapshot("1h"), snapshot("5m"), 10_000_000L)
        assertEquals(AnalysisStatus.READY, result.status)
        assertEquals(StrategySignal.LONG, result.direction)
        assertFalse(result.executionEligible)
    }

    @Test fun mismatchedTimeframeOrderFailsClosed() {
        val result = MultiTimeframeEngine.evaluate(snapshot("1h"), snapshot("4h"), snapshot("5m"), 10_000_000L)
        assertEquals(AnalysisStatus.TIMEFRAME_MISMATCH, result.status)
    }

    @Test fun walkForwardProducesChronologicalOutOfSampleFolds() {
        val data = (0 until 420).map { i ->
            val close = 100.0 + kotlin.math.sin(i / 8.0) * 8.0 + i * 0.01
            MarketBar(i * 60_000L, close, close + 0.4, close - 0.4, close, 100.0)
        }
        val result = WalkForwardEngine.run(data, WalkForwardConfig(180, 60, 60, BacktestConfig(5, 12)))
        assertEquals(4, result.folds.size)
        assertTrue(result.folds.zipWithNext().all { (a, b) -> a.testEndMillis < b.testStartMillis })
        assertTrue(result.aggregateReturnPct.isFinite())
        assertTrue(result.notes.any { it.contains("Research only") })
    }

    @Test fun walkForwardCompoundsPartialFillExposureRatherThanFullNotional() {
        val data = (0 until 420).map { i ->
            val close = 100.0 + kotlin.math.sin(i / 8.0) * 8.0 + i * 0.01
            MarketBar(i * 60_000L, close, close + 0.4, close - 0.4, close, 100.0)
        }
        val full = WalkForwardEngine.run(data, WalkForwardConfig(180, 60, 60,
            BacktestConfig(5, 12, assumedFillFraction = 1.0)))
        val half = WalkForwardEngine.run(data, WalkForwardConfig(180, 60, 60,
            BacktestConfig(5, 12, assumedFillFraction = 0.5)))
        assertTrue(full.folds.isNotEmpty() && half.folds.isNotEmpty())
        assertTrue(half.aggregateReturnPct < full.aggregateReturnPct)
    }

    @Test(expected = IllegalArgumentException::class)
    fun walkForwardRejectsInsufficientData() {
        WalkForwardEngine.run(bars(100), WalkForwardConfig(180, 60, 60, BacktestConfig(5, 12)))
    }
}
