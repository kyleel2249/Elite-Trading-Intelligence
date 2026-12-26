package com.scalper.bot.trading

import com.scalper.bot.history.AuditCodec
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditRecord
import com.scalper.bot.history.AuditStage
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MtfSetupTest {
    private val hour = 3_600_000L
    private val m5 = 300_000L

    private fun series(t: LongArray, c: DoubleArray, pad: Double = 0.0002) = Series(
        t, DoubleArray(c.size) { c[it] - 0.0001 }, DoubleArray(c.size) { c[it] + pad }, DoubleArray(c.size) { c[it] - pad }, c,
        DoubleArray(c.size) { 100.0 })

    private fun rising(n: Int, step: Long) = series(LongArray(n) { it * step }, DoubleArray(n) { 1.2000 + it * 0.001 })
    private fun flat(n: Int, step: Long, at: Double) = series(LongArray(n) { it * step }, DoubleArray(n) { at })

    private fun evaluate(h4: Series, h1: Series, m: Series) = ForexMultiTimeframeBreakRetest.evaluate("GBPUSDUSDT", h4, h1, m)

    @Test fun waitingDecisionExposesDirectionZoneAndDistance() {
        val h4 = rising(80, 4 * hour)
        val d = evaluate(h4, flat(40, hour, 1.2700), flat(80, m5, 1.2700))
        val e = d.setup!!
        assertNull(d.signal)
        assertEquals("waiting for H1 candle close beyond the H4 structural zone", d.note)
        assertEquals(MtfStage.WAITING_BREAKOUT, e.stage)
        assertEquals("BULLISH", e.directionLabel)
        assertNotNull(e.h4Resistance)
        assertNotNull(e.h4Support)
        assertTrue(e.distancePips!! < 0.0)
        assertNull(e.breakoutOpenMs)
    }

    @Test fun neutralAndShortHistoryAreNamed() {
        assertEquals(MtfStage.H4_NEUTRAL, evaluate(flat(80, 4 * hour, 1.25), flat(40, hour, 1.25), flat(80, m5, 1.25)).setup!!.stage)
        assertEquals(MtfStage.DATA_UNAVAILABLE, evaluate(flat(10, 4 * hour, 1.25), flat(40, hour, 1.25), flat(80, m5, 1.25)).setup!!.stage)
    }

    private fun evidence(stage: MtfStage, dir: Int = 1, breakout: Long? = 10 * hour, resistance: Double = 1.3000, at: Long = 0L) =
        MtfEvidence(stage, stage.name, dir, resistance, 1.2000, at, 1.3010, 0.001, breakout, breakout?.let { 1.3010 }, null, at)

    private fun run(vararg steps: MtfEvidence): MtfTrack =
        steps.foldIndexed(MtfTrack()) { i, t, e -> MtfSetupTracker.advance(t, e, (i + 1) * m5).track }

    @Test fun oneSetupWalksToEntryReady() {
        val t = run(evidence(MtfStage.WAITING_BREAKOUT, breakout = null), evidence(MtfStage.BREAKOUT_CONFIRMED),
            evidence(MtfStage.CONFIRMATION_PENDING), evidence(MtfStage.CONFIRMATION_PENDING), evidence(MtfStage.ENTRY_READY))
        assertEquals(listOf(MtfStage.WAITING_BREAKOUT, MtfStage.BREAKOUT_CONFIRMED, MtfStage.CONFIRMATION_PENDING, MtfStage.ENTRY_READY),
            t.history.map { it.to })
        assertEquals(1, t.setupsSeen)
        assertEquals(5, t.evaluations)
    }

    @Test fun repeatedObservationsAreNotNewSetups() {
        val e = evidence(MtfStage.WAITING_BREAKOUT, breakout = null)
        val t = run(e, e, e, e)
        assertEquals(1, t.history.size)
        assertEquals(0, t.setupsSeen)
    }

    @Test fun rolledZoneExpiresWithAReason() {
        val t = run(evidence(MtfStage.BREAKOUT_CONFIRMED), evidence(MtfStage.WAITING_BREAKOUT, breakout = null, resistance = 1.3050))
        assertEquals(MtfStage.EXPIRED, t.lastEnded!!.to)
        assertTrue(t.lastEnded!!.reason.contains("H4 zone moved"))
        assertNull(t.setupId)
    }

    @Test fun agedBreakoutRetestWindowAndDirectionChangeAreExplained() {
        assertTrue(run(evidence(MtfStage.BREAKOUT_CONFIRMED), evidence(MtfStage.WAITING_BREAKOUT, breakout = null))
            .lastEnded!!.reason.contains("older than 8 H1"))
        assertTrue(run(evidence(MtfStage.CONFIRMATION_PENDING), evidence(MtfStage.BREAKOUT_CONFIRMED))
            .lastEnded!!.reason.contains("older than 12 M5"))
        val flipped = run(evidence(MtfStage.BREAKOUT_CONFIRMED), evidence(MtfStage.H4_NEUTRAL, dir = 0, breakout = null))
        assertEquals(MtfStage.FAILED, flipped.lastEnded!!.to)
        assertTrue(flipped.lastEnded!!.reason.contains("direction changed"))
    }

    @Test fun failureIsRecordedOnceAndOutageKeepsTheSetup() {
        val failed = evidence(MtfStage.FAILED)
        val t = run(evidence(MtfStage.BREAKOUT_CONFIRMED), failed, failed)
        assertEquals(listOf(MtfStage.BREAKOUT_CONFIRMED, MtfStage.FAILED), t.history.map { it.to })
        assertEquals(1, t.setupsSeen)
        val outage = run(evidence(MtfStage.BREAKOUT_CONFIRMED), MtfEvidence(MtfStage.DATA_UNAVAILABLE, "no candles"))
        assertEquals(MtfStage.BREAKOUT_CONFIRMED, outage.tracked!!.stage)
        assertNotNull(outage.setupId)
    }

    @Test fun longGapExpiresAnOpenSetup() {
        val first = MtfSetupTracker.advance(MtfTrack(), evidence(MtfStage.BREAKOUT_CONFIRMED), 0L).track
        val later = MtfSetupTracker.advance(first, evidence(MtfStage.BREAKOUT_CONFIRMED), 10 * hour)
        assertEquals(MtfStage.EXPIRED, later.transitions.first().to)
    }

    @Test fun scheduleFollowsCandleCloses() {
        val now = 20 * hour + 60_000L
        val h1Open = 19 * hour
        val waiting = evidence(MtfStage.WAITING_BREAKOUT, at = h1Open)
        assertEquals(21 * hour, MtfScanSchedule.nextDueMs(waiting, now))
        val following = evidence(MtfStage.BREAKOUT_CONFIRMED, at = 20 * hour - m5)
        assertEquals(20 * hour + m5, MtfScanSchedule.nextDueMs(following, now))
        assertEquals(now, MtfScanSchedule.nextDueMs(evidence(MtfStage.ENTRY_READY), now))
        assertEquals(now, MtfScanSchedule.nextDueMs(MtfEvidence(MtfStage.DATA_UNAVAILABLE, "x"), now))
    }

    @Test fun trackAndEvidenceSurviveARestart() {
        val t = run(evidence(MtfStage.BREAKOUT_CONFIRMED), evidence(MtfStage.WAITING_BREAKOUT, breakout = null))
        assertEquals(t, MtfTrack.fromJson(t.toJson()))
    }

    @Test fun auditKeepsStateKey() {
        val r = AuditRecord(1L, "LIVE", "GBPUSDUSDT", "a", AuditStage.EVALUATION, AuditOutcome.NO_OPPORTUNITY, "w", stateKey = "k1")
        assertEquals("k1", AuditCodec.decode(AuditCodec.encode(r))!!.stateKey)
        assertNotEquals(evidence(MtfStage.WAITING_BREAKOUT).stateKey, evidence(MtfStage.WAITING_BREAKOUT, dir = -1).stateKey)
    }
}
