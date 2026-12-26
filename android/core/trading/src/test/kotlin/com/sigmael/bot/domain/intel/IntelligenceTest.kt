package com.sigmael.bot.domain.intel

import com.sigmael.bot.domain.MarketBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class IntelligenceTest {
    private fun bars(count: Int, step: (Int) -> Double): List<MarketBar> = (0 until count).map {
        val open = step(it)
        val close = step(it + 1)
        MarketBar(it * 300_000L, open, maxOf(open, close) + 0.05, minOf(open, close) - 0.05, close, 10.0 + it % 5)
    }

    private val rising = bars(300) { 100.0 + it * 0.1 }
    private val waves = bars(300) { 100.0 + sin(it / 6.0) }

    @Test
    fun steadyRiseIsATrendingRegime() {
        val regime = IntelligenceEngines.regime(rising)!!
        assertEquals("TRENDING UP", regime.regime)
        assertTrue(regime.trendEfficiency > 0.99)
    }

    @Test
    fun steadyFallIsTrendingDown() {
        assertEquals("TRENDING DOWN", IntelligenceEngines.regime(bars(100) { 200.0 - it * 0.1 })!!.regime)
    }

    @Test
    fun shortHistoryIsNotAssessed() {
        assertNull(IntelligenceEngines.regime(rising.take(10)))
        assertNull(IntelligenceEngines.liquidity(rising.take(10)))
        assertEquals(TrendState.INSUFFICIENT_DATA, TrendAnalysisEngine.evaluate(rising.take(10)).state)
    }

    @Test
    fun identicalSeriesAreFullyCorrelatedWithNoLag() {
        val link = IntelligenceEngines.correlation(waves, "PEER", waves)!!
        assertEquals(1.0, link.correlation, 1e-9)
        assertEquals(0, link.leadLagBars)
    }

    @Test
    fun executionNeedsATwoSidedBook() {
        assertEquals(0, IntelligenceEngines.execution(null).quality)
        val good = IntelligenceEngines.execution(OrderBook(listOf(BookLevel(100.0, 100.0)), listOf(BookLevel(100.01, 100.0))))
        assertEquals("LIMIT / PASSIVE PREFERRED", good.method)
        val crossed = IntelligenceEngines.execution(OrderBook(listOf(BookLevel(101.0, 1.0)), listOf(BookLevel(100.0, 1.0))))
        assertTrue(crossed.method.startsWith("BLOCKED"))
    }

    @Test
    fun portfolioFlagsConcentration() {
        val result = IntelligenceEngines.portfolio(listOf(Exposure("XAUUSDT", true, 100.0)))
        assertEquals(100.0, result.largestSymbolSharePct, 1e-9)
        assertEquals(2, result.warnings.size)
    }

    @Test
    fun validationRequiresThirtySamples() {
        assertNull(IntelligenceEngines.validate(List(29) { 1.0 }).winRatePct)
        assertEquals(100.0, IntelligenceEngines.validate(List(30) { 1.0 }).winRatePct!!, 1e-9)
    }

    @Test
    fun unreadAccountIsNeverShownAsAnEmptyOne() {
        val snapshot = IntelligenceEngines.evaluate("XAUUSDT", rising, null, mapOf("PEER" to waves), null, now = 1L)
        assertNull(snapshot.portfolio)
        assertNotNull(snapshot.regime)
        val text = IntelReport.text(snapshot)
        assertTrue(text.contains("PORTFOLIO-WIDE RISK"))
        assertTrue(text.contains("Save Bitget keys"))
    }
}
