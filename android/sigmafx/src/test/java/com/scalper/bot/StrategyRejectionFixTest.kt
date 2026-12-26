package com.scalper.bot

import com.scalper.bot.agents.AgentCycle
import com.scalper.bot.agents.HypothesisLedger
import com.scalper.bot.agents.Regime
import com.scalper.bot.agents.Research
import com.scalper.bot.agents.SessionEvidence
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.TradingSession
import com.scalper.bot.trading.CandleRotation
import com.scalper.bot.trading.MarketCandle
import com.scalper.bot.trading.RejectedRegistry
import com.scalper.bot.trading.TakeProfitLadder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for "every strategy is rejected and the market keeps scanning". */
class StrategyRejectionFixTest {
    private val spec = AgentCycle.generate(Research(Regime.RANGING, 0.06, 0.0)).first()
    private val hour = HypothesisLedger.RETEST_AFTER_MS

    @Test fun gateFailureIsRetestedOnNewerCandles() {
        val ledger = HypothesisLedger()
        ledger.record(spec, "EURUSDT", "RANGING", "GATES", "in-sample trades 3 < 10", null, 0L)
        assertNotNull(ledger.isKnownBad(spec, "EURUSDT", "RANGING", hour - 1))
        assertNull(ledger.isKnownBad(spec, "EURUSDT", "RANGING", hour))
        ledger.record(spec, "EURUSDT", "RANGING", "GATES", "in-sample trades 4 < 10", null, hour)
        assertNotNull(ledger.isKnownBad(spec, "EURUSDT", "RANGING", hour + 1))
        assertEquals(1, ledger.entries().size)
    }

    @Test fun realFailureStaysAndOverridesAWindowVerdict() {
        val ledger = HypothesisLedger()
        ledger.record(spec, "EURUSDT", "RANGING", "GATES", "too thin", null, 0L)
        ledger.record(spec, "EURUSDT", "RANGING", "BREAKER", "loses money on sealed data at 2x costs", null, 1L)
        assertNotNull(ledger.isKnownBad(spec, "EURUSDT", "RANGING", 1000 * hour))
    }

    @Test fun tooFewSealedTradesIsNotAPermanentBan() {
        RejectedRegistry.clear()
        val ledger = HypothesisLedger().also { it.permanentRejections = true }
        ledger.record(spec, "EURUSDT", "RANGING", "INCONCLUSIVE", "inconclusive: 1 sealed trades (need 3)", null, 0L)
        assertTrue(RejectedRegistry.all().isEmpty())
        assertNull(ledger.isKnownBad(spec, "EURUSDT", "RANGING", hour))
    }

    @Test fun bansSavedByOlderBuildsForThinDataAreReleased() {
        val saved = """[{"k":"SPEC:a","r":"BREAKER: inconclusive: 0 sealed trades (need 3)","s":"a","at":1,"live":false},""" +
            """{"k":"SPEC:b","r":"BREAKER: loses money on sealed data at 2x costs","s":"b","at":1,"live":false}]"""
        var written: String? = null
        RejectedRegistry.attach(saved) { written = it }
        assertNull(RejectedRegistry.get("SPEC:a"))
        assertNotNull(RejectedRegistry.get("SPEC:b"))
        assertFalse(written!!.contains("SPEC:a"))
        RejectedRegistry.clear()
    }

    @Test fun quietForexMarketsStillGetTargetsThatClearCosts() {
        AgentCycle.generate(Research(Regime.RANGING, 0.04, 0.0)).forEach {
            assertTrue(it.slPct >= AgentCycle.MIN_STOP_PCT)
            assertTrue(it.tpPct >= 2 * TakeProfitLadder.FEE_ROUND_TRIP_PCT)
        }
    }

    /** Flat candles, then a sweep of the low, a displacement leaving a gap, and a retest, each on its own candle. */
    private fun sequence(): List<MarketCandle> {
        val flat = (0 until 30).map { MarketCandle(it * 900_000L, 100.0, 100.2, 99.8, if (it % 2 == 0) 100.05 else 99.95, 10.0) }
        fun bar(i: Int, o: Double, h: Double, l: Double, c: Double) = MarketCandle(i * 900_000L, o, h, l, c, 10.0)
        return flat + listOf(
            bar(30, 99.95, 100.0, 99.5, 99.9),      // sweeps the 99.8 low and closes back above it
            bar(31, 99.9, 100.6, 99.9, 100.55),     // displacement through structure
            bar(32, 100.55, 100.8, 100.4, 100.7),   // leaves a gap above the sweep candle's high
            bar(33, 100.7, 100.75, 100.2, 100.6),   // retests the gap
            bar(34, 100.6, 100.6, 100.6, 100.6)     // forming candle, ignored
        )
    }

    @Test fun sessionSetupMayUnfoldOverSeveralCandles() {
        val e = SessionRuntime.analyze(sequence(), true)
        assertEquals("long", e.setupDirection)
        assertTrue(e.sweep && e.reclaim && e.displacement && e.fvg && e.retest && e.bosConfirmed)
        val ready = e.copy(cvdConfirmed = true, tapeAggressionConfirmed = true, spreadBps = 2.0, expectedSlippageBps = 1.0, marketIntelligenceAvailable = true)
        assertTrue(SessionRuntime.evaluate(TradingSession.LONDON, ready, "trend", false, false, "LONG").allowed)
        assertTrue(SessionRuntime.evaluate(TradingSession.NEW_YORK, ready, "trend", false, false, "LONG").allowed)
        assertFalse(SessionRuntime.evaluate(TradingSession.LONDON, ready, "trend", false, false, "SHORT").allowed)
    }

    @Test fun flatMarketStillFailsTheSessionGate() {
        val flat = (0 until 40).map { MarketCandle(it * 900_000L, 100.0, 100.2, 99.8, 100.0, 10.0) }
        val e: SessionEvidence = SessionRuntime.analyze(flat, true)
        assertFalse(e.sweep || e.displacement || e.fvg || e.retest)
    }

    @Test fun aJudgedPairYieldsToOthersUntilTheCandleCloses() {
        val r = CandleRotation()
        r.judged("forward:EURUSDT", 1_000L)
        assertFalse(r.due("forward:EURUSDT", 2_000L))
        assertTrue(r.due("forward:GBPUSDT", 2_000L))
        assertTrue(r.due("live:EURUSDT", 2_000L))
        assertEquals(1, r.waiting("forward", 2_000L))
        assertTrue(r.due("forward:EURUSDT", 15 * 60_000L))
    }
}
