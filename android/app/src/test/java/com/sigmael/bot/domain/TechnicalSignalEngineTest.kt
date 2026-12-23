package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TechnicalSignalEngineTest {
    private fun bars(closes: List<Double>): List<MarketBar> = closes.mapIndexed { index, close ->
        MarketBar(index.toLong(), close, close * 1.002, close * 0.998, close, 100.0)
    }

    @Test
    fun sustainedRiseProducesBullishInformationalAssessment() {
        val assessment = TechnicalSignalEngine.assess(bars((1..40).map { 100.0 + it * 0.8 }))
        assertEquals(SignalBias.BULLISH, assessment.bias)
        assertEquals(SignalRegime.TRENDING, assessment.regime)
        assertTrue(assessment.confidence in 0.0..0.75)
        assertFalse(assessment.isTradeAuthorization)
    }

    @Test
    fun insufficientHistoryNeverProducesDirectionalSignal() {
        val assessment = TechnicalSignalEngine.assess(bars((1..8).map { it.toDouble() }))
        assertEquals(SignalBias.NEUTRAL, assessment.bias)
        assertEquals(SignalRegime.INSUFFICIENT_DATA, assessment.regime)
        assertEquals(0.0, assessment.confidence, 0.0)
        assertFalse(assessment.isTradeAuthorization)
    }

    @Test
    fun sidewaysMarketRemainsNeutralOrRanging() {
        val closes = (0..40).map { 100.0 + if (it % 2 == 0) 0.1 else -0.1 }
        val assessment = TechnicalSignalEngine.assess(bars(closes))
        assertEquals(SignalBias.NEUTRAL, assessment.bias)
        assertEquals(SignalRegime.RANGING, assessment.regime)
        assertFalse(assessment.isTradeAuthorization)
    }
}
