package com.scalper.bot

import com.scalper.bot.agents.*
import com.scalper.bot.risk.RiskGuard
import com.scalper.bot.strategy.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AgentCycleTest {
    private fun randomWalk(n: Int, seed: Long, vol: Double = 0.003, drift: Double = 0.0): Series {
        val rnd = java.util.Random(seed)
        val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n)
        var p = 100.0
        for (i in 0 until n) {
            o[i] = p
            p *= 1 + drift + rnd.nextGaussian() * vol
            c[i] = p
            h[i] = maxOf(o[i], c[i]) * (1 + Math.abs(rnd.nextGaussian()) * vol * 0.3)
            l[i] = minOf(o[i], c[i]) * (1 - Math.abs(rnd.nextGaussian()) * vol * 0.3)
        }
        return Series(LongArray(n) { it.toLong() }, o, h, l, c, DoubleArray(n) { 1.0 })
    }

    private val weekday = LocalDate.of(2026, 12, 2)

    @Test fun researchNeedsEnoughData() {
        assertNull(AgentCycle.research(randomWalk(50, 1)))
        assertNotNull(AgentCycle.research(randomWalk(400, 1)))
    }

    @Test fun generatedStrategiesAreAllValidAndStopped() {
        val specs = AgentCycle.generate(Research(Regime.RANGING, 0.3, 0.0))
        assertTrue(specs.size >= 20)
        specs.forEach {
            assertTrue(StrategyValidator.validate(it).isEmpty())
            assertTrue(it.slPct > 0 && it.tpPct / it.slPct >= 1.0)
        }
        assertEquals(specs.size, specs.map { it.id }.toSet().size)
    }

    private fun ctx(book: StrategyBook = StrategyBook(), ledger: HypothesisLedger = HypothesisLedger(), requireProven: Boolean = false) =
        CycleContext("BTCUSDT", "Bitget", 10.0, 10, "day_vega", book, ledger, RiskGuard(today = { weekday }), requireProven,
            MarketContext(0.0001, 1.0, 0.6, 3, oracleMarketStatus = "ok"), "REAL", nowMs = 1_000_000L,
            session = TradingSession.LONDON,
            sessionEvidence = SessionEvidence(sweep = true, reclaim = true, displacement = true, fvg = true, retest = true, cvdConfirmed = true, tapeAggressionConfirmed = true, spreadBps = 4.0, expectedSlippageBps = 2.0, marketDataFresh = true, marketIntelligenceAvailable = true))

    @Test fun cycleNeverTradesWithoutEveryStagePassing() {
        for (seed in 1L..2L) {
            val report = AgentCycle.run(randomWalk(400, seed), ctx())
            assertTrue(report.phases.any { it.role == AgentRole.RESEARCHER })
            assertTrue(report.phases.any { it.role == AgentRole.REVIEWER })
            if (report.decision == CycleDecision.TRADE) {
                assertNotNull(report.chosen); assertNotNull(report.intent)
                assertTrue(report.panel!!.approved)
                assertTrue(AgentCycle.passes(report.chosen!!.inSample, report.chosen!!.outOfSample, Gates()))
                assertTrue(report.intent!!.slPercent > 0)
            }
        }
    }

    @Test fun gatesRejectOverfitAndThinResults() {
        val g = Gates()
        val good = BacktestResult.of(List(20) { if (it % 3 == 0) -0.4 else 0.6 })
        assertTrue(AgentCycle.passes(good, BacktestResult.of(List(8) { if (it % 4 == 0) -0.4 else 0.6 }), g))
        assertFalse(AgentCycle.passes(good, BacktestResult.of(List(8) { -0.2 }), g))           // loses out of sample
        assertFalse(AgentCycle.passes(good, BacktestResult.of(listOf(0.6, 0.6)), g))            // too few OOS trades
        assertFalse(AgentCycle.passes(BacktestResult.of(List(3) { 0.6 }), good, g))             // too few IS trades
    }

    @Test fun bookDemotesFailingStrategyAndNeverTradesItAgain() {
        val spec = AgentCycle.generate(Research(Regime.RANGING, 0.3, 0.0)).first()
        val book = StrategyBook()
        book.register(spec, BacktestResult.of(listOf(0.5, 0.5, -0.2)))
        assertTrue(book.isTradable(spec.id, requireProven = false))
        assertFalse(book.isTradable(spec.id, requireProven = true)) // not proven yet
        repeat(9) { book.recordOutcome(spec.id, -0.4) }
        val changes = book.review()
        assertEquals(1, changes.size)
        assertEquals(StrategyStatus.DEMOTED, changes[0].to)
        assertFalse(book.isTradable(spec.id, false))
        assertTrue(book.isDemoted(spec.id))
    }

    @Test fun bookPromotesToProvenAfterRealisedEdge() {
        val spec = AgentCycle.generate(Research(Regime.RANGING, 0.3, 0.0)).first()
        val book = StrategyBook()
        book.register(spec, BacktestResult.of(listOf(0.5, 0.5, -0.2)))
        repeat(20) { book.recordOutcome(spec.id, if (it % 4 == 0) -0.3 else 0.5) }
        book.review()
        assertEquals(StrategyStatus.PROVEN, book.get(spec.id)!!.status)
        assertTrue(book.isTradable(spec.id, requireProven = true))
    }
}
