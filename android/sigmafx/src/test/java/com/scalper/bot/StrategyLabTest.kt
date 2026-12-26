package com.scalper.bot

import com.scalper.bot.lab.LabBenchmark
import com.scalper.bot.lab.LabEngine
import com.scalper.bot.lab.LabKind
import com.scalper.bot.lab.LabAnalyzer
import com.scalper.bot.lab.LabMetrics
import com.scalper.bot.lab.LabMonteCarlo
import com.scalper.bot.lab.LabOptimizer
import com.scalper.bot.lab.LabReport
import com.scalper.bot.lab.LabTarget
import com.scalper.bot.lab.LabTrade
import com.scalper.bot.lab.LabVerdict
import com.scalper.bot.lab.ForwardEntry
import com.scalper.bot.lab.ForwardView
import com.scalper.bot.lab.ParamCell
import com.scalper.bot.lab.SignalPlan
import com.scalper.bot.history.BundleSources
import com.scalper.bot.history.SessionBundle
import com.scalper.bot.history.SessionReport
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.ForwardComparison
import com.scalper.bot.trading.ForwardState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/** The Strategy Lab: metrics, verdicts, the replay, the parameter sweep, forward status and the session PDF part. */
class StrategyLabTest {
    private fun rising(n: Int): Series {
        val t = LongArray(n) { it * 900_000L }
        val c = DoubleArray(n) { 100.0 * Math.pow(1.001, it.toDouble()) }
        val o = DoubleArray(n) { if (it == 0) 100.0 else c[it - 1] }
        val h = DoubleArray(n) { c[it] * 1.0005 }
        val l = DoubleArray(n) { o[it] * 0.9995 }
        return Series(t, o, h, l, c, DoubleArray(n) { 1000.0 })
    }

    private fun target() = LabTarget(LabKind.DEPARTMENT, "FOREX:MTF_BREAK_RETEST", "GBPUSD Multi-Timeframe Strategy", "GBPUSDUSDT", "5m")

    @Test fun metricsMatchHandCalculation() {
        val m = LabMetrics.of(listOf(1.0, -0.5, 2.0, -1.0))
        assertEquals(4, m.trades)
        assertEquals(2, m.wins)
        assertEquals(1.5, m.netPct, 1e-9)
        assertEquals(2.0, m.profitFactor!!, 1e-9)
        assertEquals(1.0, m.maxDrawdownPct, 1e-9)
        assertEquals(1, m.maxLossStreak)
    }

    @Test fun monteCarloIsRepeatableAndCertainForAlwaysWinningTrades() {
        val wins = List(20) { 0.5 }
        val a = LabMonteCarlo.run(wins)!!
        assertEquals(1.0, a.probProfit, 1e-9)
        assertEquals(a, LabMonteCarlo.run(wins))
        assertEquals(null, LabMonteCarlo.run(listOf(1.0, 2.0)))
    }

    private fun spread(n: Int, pct: (Int) -> Double): List<LabTrade> = (0 until n).map { LabTrade(it * 1_000L, it * 1_000L + 500L, 1, pct(it), "TP") }

    @Test fun judgeSeparatesProfitableRejectedAndThin() {
        val good = spread(60) { if (it % 3 == 2) -0.5 else 0.9 }
        assertEquals(LabVerdict.PROFITABLE, LabAnalyzer.analyze(target(), good, 600, 0L, 60_000L).assessment.verdict)
        val bad = spread(40) { -0.3 }
        assertEquals(LabVerdict.REJECTED, LabAnalyzer.analyze(target(), bad, 600, 0L, 40_000L).assessment.verdict)
        val thin = spread(5) { 1.0 }
        assertEquals(LabVerdict.INSUFFICIENT, LabAnalyzer.analyze(target(), thin, 600, 0L, 5_000L).assessment.verdict)
    }

    @Test fun enoughTotalTradesButTooFewOutOfSampleTradesIsStillInsufficient() {
        val trades = (0 until 30).map { i -> LabTrade(i * 1_000L, i * 1_000L + 500L, 1, if (i % 4 == 0) -0.1 else 0.4, "TP") }
        val result = LabAnalyzer.analyze(target(), trades, 1000, 0L, 100_000L)
        assertEquals(LabVerdict.INSUFFICIENT, result.assessment.verdict)
        assertTrue(result.assessment.unmet.first(), result.assessment.unmet.first().contains("out-of-sample sample"))
        assertTrue(LabReport.detail(result).any { it.contains("NOT A STRATEGY FAILURE") })
    }

    @Test fun replayTradesWithoutLookAheadAndWithFiniteResults() {
        val s = rising(300)
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        val trades = LabEngine.simulate(s, 60, atr) { i -> if (i % 25 == 0) SignalPlan(1, 1.0, 0.5, 30) else null }
        assertTrue(trades.isNotEmpty())
        assertTrue(trades.all { it.netPct.isFinite() && it.exitMs >= it.entryMs })
        // The entry is the bar AFTER the signal.
        assertTrue(trades.all { it.entryMs > 59 * 900_000L })
    }

    @Test fun sweepHasEverySettingAndPicksOneOfThem() {
        val s = rising(600)
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        val votes = IntArray(s.size) { if (it >= 80 && it % 12 == 0) 1 else 0 }
        val report = LabOptimizer.optimize(s, votes, atr)
        assertNotNull(report)
        assertEquals(LabOptimizer.SL_ATR.size * LabOptimizer.REWARD_RISK.size, report!!.cells.size)
        assertTrue(report.cells.contains(report.best))
        assertEquals(3, report.lines().size)
    }

    @Test fun aFragileEdgeCannotStayProfitable() {
        val good = LabAnalyzer.analyze(target(), spread(60) { if (it % 3 == 2) -0.5 else 0.9 }, 600, 0L, 60_000L)
        assertEquals(LabVerdict.PROFITABLE, good.assessment.verdict)
        val fragileCells = List(12) { i -> ParamCell(1.0 + i * 0.1, 2.0, 20, if (i == 0) 5.0 else -1.0, 1.5, 8, if (i == 0) 2.0 else -1.0, 1.2) }
        val fragile = LabOptimizer.withOptimization(good, LabOptimizer.summarize(fragileCells))
        assertEquals(LabVerdict.PROMISING, fragile.assessment.verdict)
        val robustCells = List(12) { i -> ParamCell(1.0 + i * 0.1, 2.0, 20, 5.0, 1.5, 8, 2.0, 1.2) }
        assertEquals(LabVerdict.PROFITABLE, LabOptimizer.withOptimization(good, LabOptimizer.summarize(robustCells)).assessment.verdict)
    }

    @Test fun benchmarkIsBuyAndHold() {
        val s = rising(101)
        assertEquals((Math.pow(1.001, 100.0) - 1.0) * 100.0, LabBenchmark.holdPct(s), 1e-6)
    }

    @Test fun establishedNeedsEnoughForwardTradesThatKeepUp() {
        val entry = ForwardEntry(target(), 0L, null, emptyList())
        assertTrue(ForwardView(entry, ForwardComparison(ForwardState.ON_TRACK, 0.1, 0.1, 25, "ok")).established)
        assertFalse(ForwardView(entry, ForwardComparison(ForwardState.ON_TRACK, 0.1, 0.1, 5, "few")).established)
        assertFalse(ForwardView(entry, ForwardComparison(ForwardState.DIVERGING, 0.1, -0.1, 30, "bad")).established)
        val provisional = entry.copy(expectationProvisional = true)
        val thinView = ForwardView(provisional, ForwardComparison(ForwardState.ON_TRACK, 0.1, 0.1, 30, "ok"))
        assertFalse(thinView.established)
        assertTrue(LabReport.forwardLine(thinView).contains("PROVISIONAL"))
    }

    @Test fun csvHasOneRowPerTrade() {
        val r = LabAnalyzer.analyze(target(), spread(3) { 0.5 }, 100, 0L, 3_000L)
        assertEquals(4, LabReport.tradesCsv(r).trim().lines().size)
    }

    @Test fun theSessionPackageCarriesTheLab() {
        val window = SessionReport.ended(Instant.parse("2026-12-03T08:00:00Z").toEpochMilli(), Instant.parse("2026-12-03T18:00:00Z").toEpochMilli()).single()
        val sources = BundleSources(
            journal = emptyList(), events = emptyList(), orders = emptyList(), desk = emptyList(),
            departments = emptyList(), openPositions = emptyList(), logs = { emptySequence() }, lab = listOf("LAB LINE ONE")
        )
        val text = SessionBundle.lines(window, window.startMs, ZoneOffset.UTC, sources).joinToString("\n")
        assertTrue(text.contains("PART 11"))
        assertTrue(text.contains("LAB LINE ONE"))
    }
}
