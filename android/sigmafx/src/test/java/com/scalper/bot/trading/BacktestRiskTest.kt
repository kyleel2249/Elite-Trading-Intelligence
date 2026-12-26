package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BacktestRiskTest {
    @Test fun normalHelpersMatchKnownValues() {
        assertEquals(0.5, BacktestEvidence.normalCdf(0.0), 1e-7)
        assertEquals(0.975, BacktestEvidence.normalCdf(1.959964), 1e-6)
        assertEquals(0.025, BacktestEvidence.normalCdf(-1.959964), 1e-6)
        assertEquals(1.644854, BacktestEvidence.normalQuantile(0.95), 1e-5)
        assertEquals(-2.326348, BacktestEvidence.normalQuantile(0.01), 1e-5)
        assertEquals(3.090232, BacktestEvidence.normalQuantile(0.999), 1e-5)
    }

    @Test fun drawdownRiskIsDeterministicAndOrdered() {
        val trades = List(40) { if (it % 3 == 0) -0.4 else 0.3 }
        val a = BacktestEvidence.drawdownRisk(trades)!!
        val b = BacktestEvidence.drawdownRisk(trades)!!
        assertEquals(a, b)
        assertTrue(a.badDrawdownPct >= a.medianDrawdownPct)
        assertTrue(a.medianDrawdownPct > 0.0)
        assertTrue(a.profitableShare in 0.0..1.0)
        assertNull(BacktestEvidence.drawdownRisk(listOf(0.1, 0.2)))
        val allWins = BacktestEvidence.drawdownRisk(List(10) { 0.2 })!!
        assertEquals(0.0, allWins.badDrawdownPct, 1e-12)
        assertEquals(1.0, allWins.profitableShare, 1e-12)
    }

    @Test fun probabilisticSharpeRisesWithEvidence() {
        val edge = { n: Int -> List(n) { if (it % 2 == 0) 0.5 else -0.3 } }
        val small = BacktestEvidence.probabilisticSharpe(edge(10))!!
        val large = BacktestEvidence.probabilisticSharpe(edge(200))!!
        assertTrue(large > small)
        assertTrue(large > 0.99)
        val losing = BacktestEvidence.probabilisticSharpe(List(50) { if (it % 2 == 0) 0.3 else -0.5 })!!
        assertTrue(losing < 0.05)
        assertNull(BacktestEvidence.probabilisticSharpe(List(10) { 0.1 }))
    }

    @Test fun moreTriesRaiseTheLuckBar() {
        assertEquals(0.0, BacktestEvidence.luckBenchmark(1, 0.04), 0.0)
        val few = BacktestEvidence.luckBenchmark(3, 0.04)
        val many = BacktestEvidence.luckBenchmark(30, 0.04)
        assertTrue(few > 0.0)
        assertTrue(many > few)
        assertNotNull(BacktestEvidence.sharpe(listOf(0.1, 0.3)))
    }
}
