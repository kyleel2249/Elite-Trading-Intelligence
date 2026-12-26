package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstitutionalCandleIntelligenceTest {
    @Test fun rejectsInsufficientHistory() {
        val result = InstitutionalCandleIntelligence.analyze(emptyList())
        assertEquals(MarketRegime.INSUFFICIENT_DATA, result.regime)
        assertEquals(SetupDirection.NEUTRAL, result.direction)
        assertEquals(0, result.score)
    }

    @Test fun rejectsMalformedCandles() {
        val candles = (0 until 30).map { i ->
            MarketCandle(i.toLong(), 100.0, 101.0, 99.0, 100.0, 10.0)
        }.toMutableList()
        candles[12] = MarketCandle(12L, 100.0, 98.0, 99.0, 100.0, 10.0)
        assertEquals(MarketRegime.INSUFFICIENT_DATA, InstitutionalCandleIntelligence.analyze(candles).regime)
    }

    @Test fun higherTimeframeVolatilityDoesNotAutomaticallyVetoScalping() {
        fun result(regime: MarketRegime, direction: SetupDirection) = IntelligenceResult(
            regime, direction, 70, listOf("test"), null, null, false, false, false, false, 3.0, 2.0
        )
        val decision = MultiTimeframeIntelligenceGate.evaluate(
            result(MarketRegime.TRENDING_UP, SetupDirection.LONG),
            result(MarketRegime.TRENDING_UP, SetupDirection.LONG),
            result(MarketRegime.HIGH_VOLATILITY, SetupDirection.NEUTRAL),
            minimumScore = 50
        )
        assertTrue(decision.allowed)
        assertEquals(SetupDirection.LONG, decision.direction)
    }

    @Test fun returnsBoundedScoreAndExplainableResult() {
        val candles = (0 until 60).map { i ->
            val open = 100.0 + i * 0.15
            MarketCandle(i.toLong(), open, open + 0.35, open - 0.05, open + 0.25, if (i == 59) 50.0 else 10.0)
        }
        val result = InstitutionalCandleIntelligence.analyze(candles)
        assertTrue(result.score in 0..100)
        assertTrue(result.atrPercent >= 0.0)
        assertTrue(result.volumeRatio >= 0.0)
        assertTrue(result.reasons.isNotEmpty())
    }
}
