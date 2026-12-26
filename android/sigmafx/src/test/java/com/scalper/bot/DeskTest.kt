package com.scalper.bot

import com.scalper.bot.desk.AgentLab
import com.scalper.bot.desk.AgentStatus
import com.scalper.bot.desk.AgentStyle
import com.scalper.bot.desk.DeskAgent
import com.scalper.bot.desk.DeskCodec
import com.scalper.bot.desk.Department
import com.scalper.bot.desk.Lifecycle
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.Outcome
import com.scalper.bot.desk.OutcomeSource
import com.scalper.bot.desk.Performance
import com.scalper.bot.desk.ProbationVerdict
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.desk.RetirementPolicy
import com.scalper.bot.desk.StyleParams
import com.scalper.bot.desk.StyleSignals
import com.scalper.bot.desk.TradingDesk
import com.scalper.bot.desk.defaultAgents
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class DeskTest {
    private fun series(n: Int, volume: (Int) -> Double = { 1000.0 }, price: (Int) -> Double): Series {
        val c = DoubleArray(n) { price(it) }
        val o = DoubleArray(n) { if (it == 0) c[0] else c[it - 1] }
        val h = DoubleArray(n) { max(o[it], c[it]) * 1.001 }
        val l = DoubleArray(n) { min(o[it], c[it]) * 0.999 }
        return Series(LongArray(n) { it * 300_000L }, o, h, l, c, DoubleArray(n) { volume(it) })
    }

    private fun noisy(n: Int, seed: Long): Series {
        val r = java.util.Random(seed)
        var p = 100.0
        return series(n, { 800.0 + r.nextDouble() * 400.0 }) { p *= 1.0 + (r.nextDouble() - 0.5) * 0.01; p }
    }

    private fun outcome(id: String, at: Long, pct: Double, exit: String = "SL", regime: MarketRegime = MarketRegime.TRENDING, source: OutcomeSource = OutcomeSource.SHADOW) =
        Outcome(id, at, pct, exit, regime, source)

    // ---- regime ----

    @Test fun trendingMarketIsTrending() {
        assertEquals(MarketRegime.TRENDING, RegimeDetector.detect(series(200) { 100.0 * Math.pow(1.002, it.toDouble()) }).regime)
    }

    @Test fun choppyMarketIsRanging() {
        assertEquals(MarketRegime.RANGING, RegimeDetector.detect(series(200) { 100.0 + 2.0 * Math.sin(it * 1.0) }).regime)
    }

    @Test fun volatilitySpikeIsVolatile() {
        val s = series(200) { i -> if (i < 186) 100.0 else if (i % 2 == 0) 103.0 else 97.0 }
        assertEquals(MarketRegime.VOLATILE, RegimeDetector.detect(s).regime)
    }

    @Test fun thinVolumeIsLowLiquidity() {
        val s = series(200, volume = { if (it >= 186) 10.0 else 1000.0 }) { 100.0 + 2.0 * Math.sin(it * 1.0) }
        assertEquals(MarketRegime.LOW_LIQUIDITY, RegimeDetector.detect(s).regime)
    }

    @Test fun tooLittleHistoryIsUnknown() {
        assertEquals(MarketRegime.UNKNOWN, RegimeDetector.detect(series(30) { 100.0 }).regime)
    }

    // ---- agents ----

    @Test fun everyStyleGetsOneDefaultAgentInItsDepartment() {
        val agents = defaultAgents()
        assertEquals(AgentStyle.values().size, agents.size)
        Department.values().forEach { d ->
            assertEquals(AgentStyle.values().count { it.department == d }, agents.count { it.style.department == d })
        }
        assertTrue(agents.count { it.style.department == Department.DAY_TRADING } >= 5)
        assertTrue(agents.count { it.style.department == Department.SCALPING } >= 5)
        assertEquals(agents.size, agents.map { it.id }.toSet().size)
    }

    @Test fun everyStyleProducesOnlyValidSignalsWithoutLookahead() {
        val s = noisy(600, 7L)
        AgentStyle.values().forEach { style ->
            val p = style.range.sample(java.util.Random(3L))
            val signal = StyleSignals.build(style, s, p)
            val cut = 420
            val truncated = Series(s.t.copyOf(cut), s.o.copyOf(cut), s.h.copyOf(cut), s.l.copyOf(cut), s.c.copyOf(cut), s.v.copyOf(cut))
            val short = StyleSignals.build(style, truncated, p)
            for (i in 0 until cut) {
                val value = signal(i)
                assertTrue("$style gave $value", value in -1..1)
                assertEquals("$style looked ahead at bar $i", value, short(i))
            }
        }
    }

    @Test fun paramRangesRespectOrdering() {
        val random = java.util.Random(1L)
        AgentStyle.values().forEach { style ->
            repeat(50) {
                val p = style.range.sample(random)
                assertTrue(p.slow > p.fast)
                assertTrue(p.slPct > 0.0 && p.tpPct > 0.0 && p.maxBars > 0)
            }
        }
    }

    @Test fun paramsRoundTrip() {
        val p = StyleParams(5, 30, 1.25, 0.4, 0.9, 40)
        assertEquals(p, StyleParams.decode(p.encode()))
        assertNull(StyleParams.decode("garbage"))
    }

    // ---- lab ----

    @Test fun labNeedsEnoughHistory() {
        val r = AgentLab.research("a", AgentStyle.TREND_FOLLOWING, noisy(100, 1L), 5L)
        assertFalse(r.promoted)
        assertNull(r.chosen)
    }

    @Test fun labIsDeterministicAndPromotionImpliesSealedEvidence() {
        val s = noisy(1500, 11L)
        AgentStyle.values().forEach { style ->
            val a = AgentLab.research("x_${style.name}", style, s, 42L)
            val b = AgentLab.research("x_${style.name}", style, s, 42L)
            assertEquals(a.verdict, b.verdict)
            assertEquals(a.promoted, b.promoted)
            if (a.promoted) {
                val sealed = a.sealed
                assertNotNull(sealed)
                assertTrue(sealed!!.profitFactor >= 1.15)
                assertTrue(sealed.trades >= 8)
                assertNotNull(a.chosen)
            } else {
                assertNull(a.chosen)
            }
        }
    }

    // ---- performance ----

    @Test fun performanceMath() {
        val p = Performance.fromPcts("a", listOf(1.0, -0.5, 2.0, -1.0, -1.0))
        assertEquals(5, p.trades)
        assertEquals(2, p.wins)
        assertEquals(0.5, p.netPct, 1e-9)
        assertEquals(3.0 / 2.5, p.profitFactor!!, 1e-9)
        assertEquals(2, p.consecutiveLosses)
        assertEquals(2.0, p.maxDrawdownPct, 1e-9)
        assertNull(Performance.fromPcts("a", listOf(1.0, 2.0)).profitFactor)
    }

    @Test fun leaderboardRanksVerifiedOnlyAndNeedsEnoughTrades() {
        val agents = defaultAgents().take(3)
        val out = ArrayList<Outcome>()
        for (i in 0 until 25) {
            out += outcome(agents[0].id, i.toLong(), if (i % 4 == 0) -0.5 else 1.0)
            out += outcome(agents[1].id, i.toLong(), if (i % 2 == 0) -1.0 else 1.1)
            out += outcome(agents[2].id, i.toLong(), 5.0, source = OutcomeSource.SEALED_TEST)
        }
        val board = Performance.leaderboard(agents, out, minTrades = 20)
        assertEquals(agents[0].id, board[0].agent.id)
        assertEquals(1, board[0].rank)
        assertEquals(2, board[1].rank)
        assertNull(board[2].rank)
        assertEquals(0, board[2].performance.trades)
    }

    @Test fun departmentRollupCountsOnlyItsAgents() {
        val agents = defaultAgents()
        val day = agents.first { it.style.department == Department.DAY_TRADING }
        val rollup = Performance.departments(agents, listOf(outcome(day.id, 1L, 1.0), outcome(day.id, 2L, -0.5)))
        val dayRow = rollup.first { it.department == Department.DAY_TRADING }
        val scalpRow = rollup.first { it.department == Department.SCALPING }
        assertEquals(2, dayRow.verifiedTrades)
        assertEquals(0, scalpRow.verifiedTrades)
        assertEquals(day.id, dayRow.bestAgentId)
    }

    // ---- lifecycle ----

    private val trendAgent = DeskAgent("day_trend", AgentStyle.TREND_FOLLOWING, StyleParams(8, 30, 0.0, 0.5, 1.0, 40), AgentStatus.ACTIVE, 0L)

    @Test fun healthyAgentIsNotSuspended() {
        val out = (0 until 20).map { outcome(trendAgent.id, it.toLong(), if (it % 3 == 0) -0.4 else 0.8) }
        assertNull(Lifecycle.review(trendAgent, out, RetirementPolicy()))
    }

    @Test fun losingStreakSuspends() {
        val out = (0 until 7).map { outcome(trendAgent.id, it.toLong(), -0.5) }
        assertNotNull(Lifecycle.review(trendAgent, out, RetirementPolicy()))
    }

    @Test fun poorProfitFactorSuspends() {
        val out = (0 until 12).map { outcome(trendAgent.id, it.toLong(), if (it % 3 == 0) 0.2 else -0.3) }
        assertNotNull(Lifecycle.review(trendAgent, out, RetirementPolicy()))
    }

    @Test fun oldOutcomesBeforeReactivationAreIgnored() {
        val reactivated = trendAgent.copy(sinceMs = 1_000L)
        val old = (0 until 10).map { outcome(trendAgent.id, it.toLong(), -1.0) }
        assertNull(Lifecycle.review(reactivated, old, RetirementPolicy()))
    }

    @Test fun investigationFindsRegimeMismatch() {
        val out = (0 until 10).map { outcome(trendAgent.id, it.toLong(), -0.5, "SL", MarketRegime.RANGING) }
        val inv = Lifecycle.investigate(trendAgent, out, RetirementPolicy())
        assertEquals(MarketRegime.RANGING, inv.worstRegime)
        assertTrue(inv.hypothesis.startsWith("Regime mismatch"))
    }

    @Test fun investigationFindsStopOuts() {
        val out = (0 until 10).map { outcome(trendAgent.id, it.toLong(), -0.5, "SL", MarketRegime.TRENDING) }
        assertTrue(Lifecycle.investigate(trendAgent, out, RetirementPolicy()).hypothesis.startsWith("Stop-outs"))
    }

    @Test fun probationNeedsEnoughTradesThenEnoughProfit() {
        val probation = trendAgent.copy(status = AgentStatus.PROBATION, sinceMs = 0L)
        val policy = RetirementPolicy(probationTrades = 10)
        assertEquals(ProbationVerdict.PENDING, Lifecycle.probation(probation, (0 until 5).map { outcome(probation.id, it.toLong(), 1.0) }, policy))
        assertEquals(ProbationVerdict.PASS, Lifecycle.probation(probation, (0 until 10).map { outcome(probation.id, it.toLong(), if (it % 5 == 0) -0.5 else 0.8) }, policy))
        assertEquals(ProbationVerdict.FAIL, Lifecycle.probation(probation, (0 until 10).map { outcome(probation.id, it.toLong(), if (it % 2 == 0) -0.8 else 0.5) }, policy))
    }

    // ---- desk ----

    private fun deskWith(agent: DeskAgent) = TradingDesk(listOf(agent), RetirementPolicy(probationTrades = 5))

    @Test fun deskSuspendsAndInvestigatesADeterioratingAgent() {
        val desk = deskWith(trendAgent)
        var event: com.scalper.bot.desk.DeskEvent? = null
        for (i in 0 until 7) event = desk.record(outcome(trendAgent.id, i.toLong() + 1, -0.5), 100L + i) ?: event
        assertEquals("SUSPENDED", event?.kind)
        assertEquals(AgentStatus.SUSPENDED, desk.agents().first().status)
        assertEquals(1, desk.agents().first().suspensions)
        assertNotNull(desk.investigation(trendAgent.id))
    }

    @Test fun unverifiedOutcomesNeverChangeStatus() {
        val desk = deskWith(trendAgent)
        repeat(20) { assertNull(desk.record(outcome(trendAgent.id, it.toLong(), -2.0, source = OutcomeSource.SEALED_TEST), it.toLong())) }
        assertEquals(AgentStatus.ACTIVE, desk.agents().first().status)
    }

    @Test fun probationAgentIsActivatedAfterProvingItself() {
        val probation = trendAgent.copy(status = AgentStatus.PROBATION, sinceMs = 0L)
        val desk = deskWith(probation)
        var event: com.scalper.bot.desk.DeskEvent? = null
        for (i in 0 until 5) event = desk.record(outcome(probation.id, i.toLong() + 1, if (i == 2) -0.3 else 0.9), 50L + i) ?: event
        assertEquals("ACTIVATED", event?.kind)
        assertEquals(AgentStatus.ACTIVE, desk.agents().first().status)
    }

    @Test fun scanMutesUnsuitedAndUnverifiedAgents() {
        val trending = series(200) { 100.0 * Math.pow(1.002, it.toDouble()) }
        val rangeAgent = DeskAgent("scalp_vwap", AgentStyle.VWAP_SCALP, StyleParams(3, 15, 1.0, 0.3, 0.5, 15), AgentStatus.ACTIVE, 0L)
        val unproven = DeskAgent("day_new", AgentStyle.PULLBACK)
        val desk = TradingDesk(listOf(trendAgent, rangeAgent, unproven))
        val scan = desk.scan("BTCUSDT", trending, 1L)
        assertEquals(MarketRegime.TRENDING, scan.regime.regime)
        assertTrue(scan.muted.any { it.startsWith("scalp_vwap") && it.contains("not suited") })
        assertTrue(scan.muted.any { it.startsWith("day_new") && it.contains("unproven") })
        assertEquals(MarketRegime.TRENDING, desk.regimeOf("BTCUSDT")?.regime)
    }

    @Test fun nobodyTradesInLowLiquidity() {
        val thin = series(200, volume = { if (it >= 186) 10.0 else 1000.0 }) { 100.0 + 2.0 * Math.sin(it * 1.0) }
        val scan = TradingDesk(listOf(trendAgent)).scan("ETHUSDT", thin, 1L)
        assertEquals(MarketRegime.LOW_LIQUIDITY, scan.regime.regime)
        assertTrue(scan.signals.isEmpty())
        assertEquals(0, scan.overall.direction)
    }

    @Test fun researchOnlyTouchesUnprovenAndSuspendedAgents() {
        val desk = TradingDesk(listOf(trendAgent, DeskAgent("day_new", AgentStyle.BREAKOUT)))
        val results = desk.research(noisy(100, 2L), 10L)
        assertEquals(listOf("day_new"), results.map { it.agentId })
        assertEquals(AgentStatus.ACTIVE, desk.agents().first { it.id == trendAgent.id }.status)
    }

    // ---- persistence ----

    @Test fun codecRoundTripsAgentsOutcomesAndEvents() {
        val desk = TradingDesk(listOf(trendAgent.copy(note = "line\twith\ttabs")), RetirementPolicy())
        desk.record(outcome(trendAgent.id, 5L, 0.75, "TP", MarketRegime.TRENDING, OutcomeSource.LIVE), 6L)
        val back = DeskCodec.decode(DeskCodec.encode(desk))
        assertEquals(desk.outcomes(), back.outcomes())
        assertEquals(trendAgent.params, back.agents().first { it.id == trendAgent.id }.params)
        assertEquals(AgentStatus.ACTIVE, back.agents().first { it.id == trendAgent.id }.status)
        assertEquals(AgentStyle.values().size, back.agents().size)
    }

    @Test fun codecSurvivesCorruptInput() {
        assertEquals(AgentStyle.values().size, DeskCodec.decode(null).agents().size)
        assertEquals(AgentStyle.values().size, DeskCodec.decode("garbage\nA\tx\nO\t1").agents().size)
    }
}
