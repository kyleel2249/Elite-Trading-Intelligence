package com.scalper.bot

import com.scalper.bot.agents.AgentCycle
import com.scalper.bot.agents.CriticLab
import com.scalper.bot.agents.HypothesisLedger
import com.scalper.bot.agents.LossQueue
import com.scalper.bot.agents.PendingLoss
import com.scalper.bot.agents.Regime
import com.scalper.bot.agents.Research
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.StrategyBook
import com.scalper.bot.history.EventArchive
import com.scalper.bot.history.EventType
import com.scalper.bot.history.LearningRecorder
import com.scalper.bot.history.ReportFormat
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.TradingSession
import com.scalper.bot.trading.TradingUniverse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZoneId

class SessionAndLearningTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun winterSessionsAndStudyHour() {
        val gap = SessionSchedule.status(ms("2026-12-02T22:30:00Z"))
        assertEquals(listOf(TradingSession.ASIA), gap.open)
        val overnight = SessionSchedule.status(ms("2026-12-02T23:00:00Z"))
        assertEquals(listOf(TradingSession.ASIA), overnight.open)
        val preLondon = SessionSchedule.status(ms("2026-12-03T07:30:00Z"))
        assertEquals(listOf(TradingSession.ASIA), preLondon.open)
        assertEquals(listOf(TradingSession.LONDON), preLondon.studying)
        assertFalse(SessionSchedule.isOpen(TradingSession.ASIA, ms("2026-12-03T08:00:00Z")))
        assertEquals(listOf(TradingSession.LONDON, TradingSession.NEW_YORK), SessionSchedule.status(ms("2026-12-03T14:00:00Z")).open)
        assertEquals(listOf(TradingSession.ASIA), SessionSchedule.status(ms("2026-12-03T22:00:00Z")).open)
        assertFalse(SessionSchedule.status(ms("2026-12-05T12:00:00Z")).canTrade) // Saturday
    }

    @Test fun everyHourOfTheFxWeekHasASessionIncludingDaylightSavingMismatch() {
        // Winter, and the March weeks when New York has changed its clocks but London has not.
        for (monday in listOf("2026-12-07T00:00:00Z", "2027-03-15T00:00:00Z", "2027-06-07T00:00:00Z")) {
            var t = ms(monday)
            val end = t + 4 * 24 * 3_600_000L
            while (t < end) {
                assertTrue(Instant.ofEpochMilli(t).toString(), SessionSchedule.status(t).canTrade)
                assertTrue(SessionRuntime.current(Instant.ofEpochMilli(t).atZone(ZoneId.of("UTC"))) != null)
                t += 15 * 60_000L
            }
        }
    }

    @Test fun asiaSessionRunsFromNewYorkCloseToLondonOpen() {
        val open = SessionSchedule.nextOpen(TradingSession.ASIA, ms("2026-12-11T12:00:00Z")) // Friday: next is Sunday
        assertEquals(ms("2026-12-13T22:00:00Z"), open)
        assertEquals(ms("2026-12-14T08:00:00Z"), SessionSchedule.closeOf(TradingSession.ASIA, open))
        assertEquals(open, SessionSchedule.openedAt(TradingSession.ASIA, ms("2026-12-14T03:00:00Z")))
    }

    @Test fun agentSessionResolverCoversTheWholeFxWeek() {
        fun utc(iso: String) = Instant.parse(iso).atZone(ZoneId.of("UTC"))
        assertEquals("ASIA", SessionRuntime.current(utc("2026-12-03T01:00:00Z"))?.name)
        assertNull(SessionRuntime.current(utc("2026-12-05T12:00:00Z"))) // Saturday
        assertEquals("LONDON", SessionRuntime.current(utc("2026-12-03T09:00:00Z"))?.name)
        assertEquals("NEW_YORK", SessionRuntime.current(utc("2026-12-03T14:00:00Z"))?.name)
    }

    @Test fun daylightSavingShiftsLondon() {
        assertTrue(SessionSchedule.isOpen(TradingSession.LONDON, ms("2026-06-03T07:00:00Z")))
        assertFalse(SessionSchedule.isOpen(TradingSession.LONDON, ms("2026-12-03T07:00:00Z")))
    }

    @Test fun discardedAndNewIdeasAreRecordedPermanently() {
        val dir = tmp.newFolder()
        val archive = EventArchive(File(dir, "e.jsonl"))
        val recorder = LearningRecorder(File(dir, "seen.txt"), archive::append) { 5L }
        val specs = AgentCycle.generate(Research(Regime.RANGING, 0.3, 0.0)).take(3)
        recorder.authored("BTCUSDT", "RANGING", specs)
        recorder.authored("BTCUSDT", "RANGING", specs)
        val ledger = HypothesisLedger(cap = 1)
        ledger.listener = { e, s -> recorder.discarded(e, s.id) }
        specs.forEach { ledger.record(it, "BTCUSDT", "RANGING", "GATES", "weak", null, 6L) }
        val events = archive.read { it.toList() }
        assertEquals(1, events.count { it.type == EventType.NEW_IDEA })
        assertEquals(3, events.count { it.type == EventType.DISCARDED })
        val text = ReportFormat.ledger(events.asSequence().filter { it.type == EventType.DISCARDED }, ZoneOffset.UTC).joinToString("\n")
        assertTrue(text.contains("Detail entries listed: 3"))
    }

    @Test fun criticLabOnlyAdoptsVersionsThatPass() {
        val n = 600
        val times = LongArray(n) { it * 300_000L }
        val close = DoubleArray(n) { 100.0 + it * 0.015 + kotlin.math.sin(it * 0.17) * 0.22 }
        val open = DoubleArray(n) { if (it == 0) close[it] else close[it - 1] }
        val high = DoubleArray(n) { maxOf(open[it], close[it]) + 0.08 }
        val low = DoubleArray(n) { minOf(open[it], close[it]) - 0.08 }
        val series = Series(times, open, high, low, close, DoubleArray(n) { 1000.0 })
        val book = StrategyBook()
        val ledger = HypothesisLedger()
        CriticLab.seeds(series).forEach { spec ->
            val result = CriticLab.improve(series, spec, "BTCUSDT", book, ledger, 1L)
            assertTrue(result.attempts.size <= CriticLab.MAX_ROUNDS)
            val adopted = result.adopted
            if (adopted == null) assertTrue(result.attempts.none { it.adopted }) else assertTrue(book.get(adopted.id) != null)
        }
    }

    @Test fun lossQueuePersistsAndKeepsUnsolvedLosses() {
        val f = File(tmp.newFolder(), "q.tsv")
        LossQueue.init(f)
        LossQueue.add(PendingLoss("BTCUSDT", "Bitget", null))
        LossQueue.init(f)
        val item = LossQueue.take()!!
        assertNull(item.strategyId)
        assertFalse(LossQueue.retry(item.copy(tries = LossQueue.MAX_TRIES - 1)))
        assertEquals(1, LossQueue.size())
    }

    @Test fun everyAgentIsLimitedToTheSelectedForexTradingUniverse() {
        TradingUniverse.select(TradingUniverse.defaultSelection)
        val ny = com.scalper.bot.agents.TradingSession.NEW_YORK
        for (agent in listOf("day_atlas", "bot_vega", "Vega")) {
            assertTrue(SessionRuntime.allowedSymbol(agent, "GBPUSDUSDT", ny))
            listOf("BTCUSDT", "XRPUSDT", "ETHUSDT", "XAUTUSDT", "SOLUSDT", "SOPHUSDT", "XAUUSDT", "EURUSDUSDT")
                .forEach { assertFalse("$agent must reject non-selected/non-Forex $it", SessionRuntime.allowedSymbol(agent, it, ny)) }
        }
    }
}
