package com.scalper.bot.trading

import com.scalper.bot.desk.MarketRegime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyValidationTest {
    private val day = TradingDept.DAY
    private val span = 1_000_000L
    private val symbol = "GBPUSDUSDT"

    /** Spreads [nets] evenly across the span; regimes cycle through [regimes]. */
    private fun report(nets: List<Double>, regimes: List<MarketRegime>): BacktestReport {
        val trades = nets.mapIndexed { i, n -> DeptTrade(span * (i + 1) / (nets.size + 1), day, symbol, false, n, listOf("forex_mtf_break_retest"), "LONDON") }
        return BacktestReport(day, symbol, 1000, trades, nets.indices.map { regimes[it % regimes.size] }, 0L, span)
    }

    private val steady = List(75) { if (it % 4 == 3) -0.2 else 0.6 }

    @Test fun profitableEvidenceAcrossMarketConditionsValidates() {
        val v = StrategyValidation.assess(report(steady, listOf(MarketRegime.TRENDING, MarketRegime.RANGING)), 1L)
        assertTrue(v.reasons.toString(), v.passed)
        assertEquals(StrategyPerformanceStatus.VALIDATED, v.performanceStatus)
        assertEquals(setOf(MarketRegime.TRENDING, MarketRegime.RANGING), v.profitableRegimes)
        assertNotNull(v.expectation)
    }

    @Test fun profitableStrategyIsNotFailedBecauseOnlyOneRegimeHasEnoughEvidence() {
        val nets = List(75) { if (it % 2 == 0) 0.5 else -0.1 }
        val v = StrategyValidation.assess(report(nets, listOf(MarketRegime.TRENDING, MarketRegime.RANGING)), 1L)
        assertTrue(v.reasons.toString(), v.passed)
        assertEquals(StrategyPerformanceStatus.VALIDATED, v.performanceStatus)
        assertEquals(setOf(MarketRegime.TRENDING), v.profitableRegimes)
        assertNull(ValidationRegistry.regimeRefusal(day, symbol, MarketRegime.RANGING))
    }

    @Test fun tooFewTradesIsUnprovenAndNotProofOfFailure() {
        val v = StrategyValidation.assess(report(List(8) { 0.5 }, listOf(MarketRegime.TRENDING)), 1L)
        assertFalse(v.passed)
        assertEquals(StrategyEvidenceClass.INSUFFICIENT_EVIDENCE, v.evidenceClass)
        assertEquals(StrategyPerformanceStatus.PROMISING, v.performanceStatus)
        assertTrue(v.reasons.toString(), v.reasons.any { it.contains("trades") })
    }

    @Test fun negativeMeasuredExpectancyIsGenuineFailure() {
        val v = StrategyValidation.assess(report(List(75) { -0.2 }, listOf(MarketRegime.TRENDING)), 1L)
        assertFalse(v.passed)
        assertEquals(StrategyEvidenceClass.GENUINE_FAILURE, v.evidenceClass)
        assertEquals(StrategyPerformanceStatus.FAILED, v.performanceStatus)
    }

    @Test fun insufficientEvidenceIsNotAddedToStickyRejectedRegistry() {
        RejectedRegistry.attach(null) { }
        ValidationRegistry.attach(null) { }
        val v = StrategyValidation.assess(report(List(8) { 0.5 }, listOf(MarketRegime.TRENDING)), 1L)
        ValidationRegistry.record(v)
        assertEquals(StrategyPerformanceStatus.PROMISING, v.performanceStatus)
        assertNull(RejectedRegistry.get(RejectedRegistry.pairKey(day, symbol)))
        ValidationRegistry.clear()
    }

    @Test fun openPolicyDoesNotSuppressGenuineLiveFailureRejection() {
        val previous = EntryPolicy.mode
        EntryPolicy.select(EntryPolicyMode.OPEN)
        try {
            RejectedRegistry.attach(null) { }
            ValidationRegistry.attach(null) { }
            val failed = StrategyValidation.assess(report(List(75) { -0.2 }, listOf(MarketRegime.TRENDING)), 2L)
            assertEquals(StrategyPerformanceStatus.FAILED, failed.performanceStatus)
            ValidationRegistry.record(failed)
            assertNotNull(RejectedRegistry.get(RejectedRegistry.pairKey(day, symbol)))
            assertTrue(ValidationRegistry.describe(emptyList(), day, symbol).contains("FAILED"))
        } finally {
            ValidationRegistry.clear()
            RejectedRegistry.clear()
            EntryPolicy.select(previous)
        }
    }

    @Test fun unprovenAndPromisingStatusesDoNotBlockControlledLiveTrading() {
        ValidationRegistry.attach(null) { }
        val now = 10_000_000_000L
        assertNull(ValidationRegistry.refusal(emptyList(), day, symbol, now))
        val noEvidence = StrategyValidation.assess(report(emptyList(), listOf(MarketRegime.TRENDING)), now)
        assertEquals(StrategyPerformanceStatus.UNPROVEN, noEvidence.performanceStatus)
        ValidationRegistry.record(noEvidence)
        assertNull(ValidationRegistry.refusal(emptyList(), day, symbol, now))
        ValidationRegistry.clear()
        val unproven = StrategyValidation.assess(report(List(8) { 0.5 }, listOf(MarketRegime.TRENDING)), now)
        ValidationRegistry.record(unproven)
        assertEquals(StrategyPerformanceStatus.PROMISING, unproven.performanceStatus)
        assertNull(ValidationRegistry.refusal(emptyList(), day, symbol, now))
        assertNull(ValidationRegistry.regimeRefusal(day, symbol, MarketRegime.VOLATILE))
        ValidationRegistry.clear()
    }

    @Test fun liveForwardEvidenceIsCollectedFromActualLiveTrades() {
        ValidationRegistry.attach(null) { }
        val now = 20_000_000_000L
        val validation = StrategyValidation.assess(report(steady, listOf(MarketRegime.TRENDING, MarketRegime.RANGING)), now)
        ValidationRegistry.record(validation)
        val oldLive = List(30) { i -> DeptTrade(now - 60_000L + i, day, symbol, true, 0.5, listOf("forex_mtf_break_retest"), "LONDON") }
        assertNull(ValidationRegistry.refusal(oldLive, day, symbol, now))
        val postValidationLive = List(20) { i -> DeptTrade(now + i + 1, day, symbol, true, 0.5, listOf("forex_mtf_break_retest"), "LONDON") }
        assertNull(ValidationRegistry.refusal(postValidationLive, day, symbol, now + 100L))
        val losingLive = List(20) { i -> DeptTrade(now + i + 1, day, symbol, true, -0.1, listOf("forex_mtf_break_retest"), "LONDON") }
        assertNotNull(ValidationRegistry.refusal(losingLive, day, symbol, now + 100L))
        ValidationRegistry.clear()
    }

    @Test fun liveForwardEvidenceNeedsTwentyPostValidationTradesButDoesNotBlockBeforeThat() {
        ValidationRegistry.attach(null) { }
        val now = 30_000_000_000L
        val validation = StrategyValidation.assess(report(steady, listOf(MarketRegime.TRENDING)), now)
        ValidationRegistry.record(validation)
        val preValidation = List(30) { i -> DeptTrade(now - 60_000L + i, day, symbol, true, 0.5, listOf("forex_mtf_break_retest"), "LONDON") }
        assertNull(ValidationRegistry.refusal(preValidation, day, symbol, now))
        val shortPostValidation = List(19) { i -> DeptTrade(now + i + 1, day, symbol, true, 0.5, listOf("forex_mtf_break_retest"), "LONDON") }
        assertNull(ValidationRegistry.refusal(shortPostValidation, day, symbol, now + 100L))
        val sufficientPostValidation = List(20) { i -> DeptTrade(now + i + 1, day, symbol, true, 0.5, listOf("forex_mtf_break_retest"), "LONDON") }
        assertNull(ValidationRegistry.refusal(sufficientPostValidation, day, symbol, now + 100L))
        ValidationRegistry.clear()
    }

    @Test fun statusPersistsAndMarketRegimeNeverBecomesStrategyStatus() {
        val v = StrategyValidation.assess(report(steady, listOf(MarketRegime.TRENDING)), 5L)
        val back = ValidationRegistry.decode(ValidationRegistry.encode(listOf(v)))!!.values.single()
        assertEquals(v, back)
        assertEquals(StrategyPerformanceStatus.VALIDATED, back.performanceStatus)
        assertNull(ValidationRegistry.regimeRefusal(day, symbol, null))
        assertNull(ValidationRegistry.decode("not json"))
    }
}
