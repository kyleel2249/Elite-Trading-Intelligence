package com.scalper.bot.trading

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class TrendAnalysisEngineTest {
    private fun series(n: Int = 100, slope: Double = 0.15): List<MarketCandle> =
        (0 until n).map { i ->
            val close = 100.0 + slope * i + sin(i / 3.0) * 0.08
            MarketCandle(i * 60_000L, close - 0.03, close + 0.12, close - 0.12, close, 100.0 + (i % 5))
        }

    @Test fun risingMarketHasDirectionalEvidence() {
        val result = TrendAnalysisEngine.evaluate(series())
        assertTrue(result.valid)
        assertEquals(SetupDirection.LONG, result.direction)
        assertTrue(result.strength >= 40)
        assertTrue(result.evidence.map { it.family }.toSet().size >= 4)
    }

    @Test fun fallingMarketHasShortBias() {
        assertEquals(SetupDirection.SHORT, TrendAnalysisEngine.evaluate(series(slope = -0.15)).direction)
    }

    @Test fun insufficientOrUnorderedCandlesNeverProduceDirection() {
        assertEquals(TrendState.INSUFFICIENT_DATA, TrendAnalysisEngine.evaluate(series(30)).state)
        val unordered = series().toMutableList().also { it[50] = it[49] }
        assertEquals(SetupDirection.NEUTRAL, TrendAnalysisEngine.evaluate(unordered).direction)
    }

    @Test fun multiTimeframeCounterMoveIsClassifiedAsPullback() {
        val result = TrendAnalysisEngine.evaluateMultiTimeframe(series(), series(), series(slope = -0.03))
        assertEquals(SetupDirection.LONG, result.direction)
        assertEquals(TrendState.PULLBACK, result.state)
    }

    @Test fun higherAndMiddleTimeframeConflictWithholdsBias() {
        val result = TrendAnalysisEngine.evaluateMultiTimeframe(series(), series(slope = -0.15), series())
        assertEquals(SetupDirection.NEUTRAL, result.direction)
        assertEquals(TrendState.TRANSITION, result.state)
    }
}
