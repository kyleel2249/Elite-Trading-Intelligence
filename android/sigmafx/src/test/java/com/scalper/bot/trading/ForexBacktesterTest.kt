package com.scalper.bot.trading

import com.scalper.bot.data.Kline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForexBacktesterTest {
    @Test fun backtestRunsOnlyTheCanonicalGbpUsdPerpetual() {
        val h1 = (0 until 240).map { i ->
            val c = 1.25 + i * 0.00001
            Kline(i * 3_600_000L, c - 0.00001, c + 0.00002, c - 0.00002, c, 100.0)
        }
        val m5 = (0 until 180).map { i ->
            val c = 1.25 + i * 0.000001
            Kline(i * 300_000L, c - 0.000001, c + 0.000002, c - 0.000002, c, 10.0)
        }
        val report = ForexBacktester.run("GBPUSDUSDT", h1, m5)
        assertEquals("GBPUSDUSDT", report.symbol)
        assertEquals("FOREX:MTF_BREAK_RETEST", report.strategyId)
        assertEquals(240, report.h1Bars)
        assertEquals(180, report.m5Bars)
        assertTrue(report.status in setOf("UNPROVEN", "PROMISING", "VALIDATED", "FAILED"))
    }

    @Test fun everyNonTargetInstrumentIsExcludedFromBacktests() {
        val bars = (0 until 180).map { i ->
            Kline(i * 300_000L, 1.25, 1.2502, 1.2498, 1.25, 100.0)
        }
        for (symbol in listOf("GBPUSD", "EURUSDUSDT", "USDBRLUSDT", "BTCUSDT", "XAUTUSDT")) {
            val report = ForexBacktester.run(symbol, bars, bars)
            assertEquals(symbol, "DISABLED_NON_TARGET_INSTRUMENT", report.status)
            assertTrue(report.trades.isEmpty())
        }
    }

    @Test fun regimeRouterIsDisabledBecauseItIsNotTheApprovedStrategy() {
        val bars = (0 until 180).map { i ->
            Kline(i * 300_000L, 5.0, 5.0002, 4.9998, 5.0, 100.0)
        }
        val report = ForexBacktester.runRegimeAware("GBPUSDUSDT", bars)
        assertEquals("DISABLED_NON_APPROVED_STRATEGY", report.status)
        assertEquals("DISABLED:FOREX:REGIME_ROUTER", report.strategyId)
        assertTrue(report.trades.isEmpty())
    }

    @Test fun validationCoverageContainsOnlyTheDedicatedContract() {
        assertEquals(listOf("GBPUSDUSDT"), com.scalper.bot.agents.ForexValidationRunner.selectedForexPairs())
        assertEquals(listOf("GBPUSDUSDT"), com.scalper.bot.agents.ForexValidationRunner.backtestPairs())
    }

    @Test fun executionCostsAreExplicit() {
        assertEquals(0.18, ForexBacktester.ROUND_TRIP_COST_PCT, 1e-9)
    }
}
