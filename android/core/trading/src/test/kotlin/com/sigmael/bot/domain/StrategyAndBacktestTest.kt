package com.sigmael.bot.domain

import org.junit.Assert.*
import org.junit.Test

class StrategyAndBacktestTest {
    private fun bars(closes: List<Double>): List<MarketBar> = closes.mapIndexed { index, close ->
        MarketBar(index * 60_000L, close, close * 1.002, close * 0.998, close, 100.0)
    }

    @Test fun insufficientHistoryNeverCreatesDirectionalSignal() {
        val result = StrategyEngine.evaluate(bars(listOf(100.0, 101.0, 102.0)))
        assertEquals(StrategySignal.FLAT, result.signal)
        assertFalse(result.executionEligible)
    }

    @Test fun backtestUsesOnlyValidBarsAndReportsCosts() {
        val prices = (0..80).map { i -> 100.0 + i * 0.5 + kotlin.math.sin(i / 3.0) * 2.0 } +
            (81..140).map { i -> 140.0 - (i - 80) * 0.6 + kotlin.math.sin(i / 2.0) }
        val result = BacktestEngine.run(bars(prices), BacktestConfig(5, 12, 5.0, 2.0))
        assertEquals(prices.size, result.barsUsed)
        assertTrue(result.totalReturnPct.isFinite())
        assertTrue(result.maxDrawdownPct >= 0.0)
        assertTrue(result.trades.all { it.netReturnPct.isFinite() })
        assertTrue(result.notes.isNotEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidCostsAreRejected() {
        BacktestConfig(feeBpsPerSide = Double.NaN)
    }
}
