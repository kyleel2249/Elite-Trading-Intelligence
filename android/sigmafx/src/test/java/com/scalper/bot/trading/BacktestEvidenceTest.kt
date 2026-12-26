package com.scalper.bot.trading

import com.scalper.bot.data.Kline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BacktestEvidenceTest {
    private fun trade(at: Long, net: Double) = DeptTrade(at, TradingDept.DAY, "EURUSDUSDT", false, net, emptyList(), "London")

    @Test fun aClearEdgeSitsAboveZeroAndNoiseDoesNot() {
        val edge = BacktestEvidence.meanInterval(List(60) { if (it % 4 == 0) -0.1 else 0.3 })!!
        assertTrue(edge.lowPct > 0.0)
        val noise = BacktestEvidence.meanInterval(List(60) { if (it % 2 == 0) -0.5 else 0.5 })!!
        assertTrue(noise.lowPct < 0.0 && noise.highPct > 0.0)
        assertNull(BacktestEvidence.meanInterval(listOf(0.1, 0.2)))
    }

    @Test fun slicesAndNeededSampleAreCounted() {
        val trades = listOf(trade(10L, 1.0), trade(30L, -1.0), trade(50L, 1.0), trade(99L, 1.0))
        assertEquals(3 to 4, BacktestEvidence.folds(trades, 0L, 100L))
        assertNull(BacktestEvidence.tradesNeeded(listOf(-0.1, -0.2)))
        assertNotNull(BacktestEvidence.tradesNeeded(listOf(0.5, -0.4, 0.3)))
    }

    @Test fun reportLinesStateCoverage() {
        val report = BacktestReport(TradingDept.DAY, "EURUSDUSDT", 6000, listOf(trade(1L, 0.2)), emptyList(), 0L, 86_400_000L * 62)
        assertEquals("Coverage: 6000 candles over 62.0 days, 1 trades", BacktestEvidence.lines(report).first())
        assertTrue(BacktestEvidence.pooled(listOf(report)).single().startsWith("Day Trading, 1 pair(s) together"))
    }

    @Test fun aGapThroughTheStopFillsAtTheOpen() {
        val bars = listOf(Kline(0L, 100.0, 100.5, 99.5, 100.0, 1.0), Kline(1L, 97.0, 97.5, 96.0, 97.0, 1.0))
        val long = ForexBacktester.exitOf(1, 99.0, 103.0, bars, 0)!!
        assertEquals(97.0, long.price, 1e-9)
        assertEquals("LOSS", long.result)
        assertNull(ForexBacktester.exitOf(1, 90.0, 103.0, bars, 0))
    }
}
