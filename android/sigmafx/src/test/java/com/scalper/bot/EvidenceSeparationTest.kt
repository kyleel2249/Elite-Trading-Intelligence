package com.scalper.bot

import com.scalper.bot.agents.AgentCycle
import com.scalper.bot.agents.Gates
import com.scalper.bot.agents.HypothesisLedger
import com.scalper.bot.agents.Regime
import com.scalper.bot.agents.Research
import com.scalper.bot.agents.SessionEvidence
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.StrategyBook
import com.scalper.bot.agents.StrategyStatus
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.trading.BacktestReport
import com.scalper.bot.trading.DeptTrade
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.Evidence
import com.scalper.bot.trading.EvidenceClass
import com.scalper.bot.trading.FilterDiagnostics
import com.scalper.bot.trading.Finding
import com.scalper.bot.trading.FindingKind
import com.scalper.bot.trading.MarketCandle
import com.scalper.bot.trading.RejectedRegistry
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.StrategyValidation
import com.scalper.bot.trading.TradingDept
import com.scalper.bot.trading.ValidationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Thin data is never reported or punished as a failed strategy. */
class EvidenceSeparationTest {
    private val spec = AgentCycle.generate(Research(Regime.RANGING, 0.06, 0.0)).first()

    @Before fun strict() { EntryPolicy.reset(); RejectedRegistry.clear(); ValidationRegistry.clear() }
    @After fun clean() { EntryPolicy.reset(); RejectedRegistry.clear(); ValidationRegistry.clear() }

    @Test fun aRuleThatNeverFiredHasNoPerformanceFailures() {
        val none = BacktestResult.of(emptyList())
        val findings = AgentCycle.gateFindings(none, none, Gates())
        assertEquals(EvidenceClass.INSUFFICIENT_EVIDENCE, Evidence.classify(findings))
        assertFalse(AgentCycle.passes(none, none, Gates()))
        val why = AgentCycle.gateFailure(none, none, Gates())!!
        assertFalse(why, why.contains("PF"))
    }

    @Test fun enoughLosingTradesIsAMeasuredFailure() {
        val losing = BacktestResult.of(List(20) { -0.2 })
        val findings = AgentCycle.gateFindings(losing, losing, Gates())
        assertEquals(EvidenceClass.FAILED, Evidence.classify(findings))
        assertTrue(findings.all { it.sample >= 4 })
    }

    @Test fun ledgerKeepsFiltersNumbersAndVerdict() {
        val ledger = HypothesisLedger()
        val none = BacktestResult.of(emptyList())
        val findings = AgentCycle.gateFindings(none, none, Gates())
        ledger.record(spec, "EURUSDT", "RANGING", "INCONCLUSIVE", "too few trades", null, 0L, findings = findings)
        val entry = ledger.entries().single()
        assertEquals(EvidenceClass.INSUFFICIENT_EVIDENCE, entry.evidence)
        val text = entry.explain().joinToString("\n")
        assertTrue(text, text.contains("NOT ENOUGH EVIDENCE") && text.contains("in-sample trade count") && text.contains("needed 10.00"))
        assertEquals(findings, Evidence.decode(Evidence.encode(entry.findings)))
    }

    private fun report(nets: List<Double>) = BacktestReport(TradingDept.DAY, "BTCUSDT", 1000,
        nets.mapIndexed { i, n -> DeptTrade(1_000_000L * (i + 1) / (nets.size + 1), TradingDept.DAY, "BTCUSDT", false, n, listOf("bos"), "LONDON") },
        nets.indices.map { MarketRegime.TRENDING }, 0L, 1_000_000L)

    @Test fun thinValidationNeverBansThePair() {
        EntryPolicy.attach("STRICT") {}
        for (nets in listOf(emptyList(), List(5) { -0.4 })) {
            val v = StrategyValidation.assess(report(nets), 1L)
            assertFalse(v.passed)
            assertEquals(v.reasons.toString(), EvidenceClass.INSUFFICIENT_EVIDENCE, v.evidence)
            ValidationRegistry.record(v)
        }
        assertTrue(RejectedRegistry.all().isEmpty())
    }

    @Test fun measuredValidationFailureStillBansLive() {
        EntryPolicy.attach("STRICT") {}
        val v = StrategyValidation.assess(report(List(40) { -0.3 }), 1L)
        assertEquals(EvidenceClass.FAILED, v.evidence)
        ValidationRegistry.record(v)
        val key = RejectedRegistry.pairKey(TradingDept.DAY, "BTCUSDT")
        assertNotNull(RejectedRegistry.blocked(key, live = true))
        assertNull(RejectedRegistry.blocked(key, live = false))
    }

    @Test fun olderThinDataPairBansAreReleased() {
        val saved = """[{"k":"PAIR:DAY:A","r":"only 0 historical trades, 15 needed","s":"v","at":1,"live":true},""" +
            """{"k":"PAIR:DAY:B","r":"not profitable after costs","s":"v","at":1,"live":true}]"""
        RejectedRegistry.attach(saved) {}
        assertNull(RejectedRegistry.get("PAIR:DAY:A"))
        assertNotNull(RejectedRegistry.get("PAIR:DAY:B"))
    }

    @Test fun probationIsCappedAndEndsWhenTheStrategyPasses() {
        EntryPolicy.attach("STRICT") {}
        val book = StrategyBook()
        val result = BacktestResult.of(listOf(0.4, 0.4))
        assertTrue(book.registerProbation(spec, result))
        assertTrue(book.isTradable(spec.id, requireProven = false))
        assertFalse(book.isTradable(spec.id, requireProven = true))
        repeat(25) { book.recordOutcome(spec.id, 0.5) }
        book.review()
        assertEquals(StrategyStatus.PROBATION, book.get(spec.id)!!.status) // profit alone never opens Live
        book.register(spec, result)
        assertEquals(StrategyStatus.APPROVED, book.get(spec.id)!!.status)
        repeat(StrategyBook.MAX_PROBATION) { assertTrue(book.registerProbation(spec.copy(id = "p$it"), result)) }
        assertFalse(book.registerProbation(spec.copy(id = "one-too-many"), result))
    }

    @Test fun orderFlowIsReadForTheSideBeingTraded() {
        val e = SessionEvidence(bias = "long", cvdConfirmed = true, tapeAggressionConfirmed = true, flowLong = true, flowShort = false)
        assertFalse(e.forSide("SHORT").cvdConfirmed)
        assertTrue(e.forSide("LONG").tapeAggressionConfirmed)
    }

    @Test fun thereIsNoSessionAtTheWeekend() {
        for (day in listOf(12, 13)) { // Saturday and Sunday, December 2026
            val noon = ZonedDateTime.of(2026, 12, day, 14, 0, 0, 0, ZoneId.of("UTC"))
            assertNull(SessionRuntime.current(noon))
            assertFalse(SessionSchedule.status(noon.toInstant().toEpochMilli()).canTrade)
        }
        val sunday = ZonedDateTime.of(2026, 12, 13, 14, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        val monday = ZonedDateTime.of(2026, 12, 14, 8, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(monday, SessionSchedule.nextOpen(com.scalper.bot.trading.TradingSession.LONDON, sunday))
    }

    @Test fun aStalledFeedIsNotFresh() {
        val c = listOf(MarketCandle(0L, 1.0, 1.0, 1.0, 1.0, 1.0))
        assertTrue(SessionRuntime.candlesCurrent(c, 900_000L, 1_000_000L))
        assertFalse(SessionRuntime.candlesCurrent(c, 900_000L, 3_600_000L))
        assertFalse(SessionRuntime.candlesCurrent(emptyList(), 900_000L, 0L))
    }

    @Test fun diagnosticsNameAFilterThatNeverActsAlone() {
        fun f(name: String) = Finding(name, FindingKind.PERFORMANCE_FAILURE, 0.0, 1.0, 20, name)
        val ideas = List(12) { listOf(f("profit factor"), f("net result")) } + List(3) { listOf(f("profit factor")) }
        val report = FilterDiagnostics.report(ideas).joinToString("\n")
        assertTrue(report, report.contains("net result: stopped 12, alone 0") && report.contains("redundant"))
    }
}
