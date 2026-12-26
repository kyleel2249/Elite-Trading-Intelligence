package com.scalper.bot

import com.scalper.bot.desk.AgentLab
import com.scalper.bot.desk.AgentSignal
import com.scalper.bot.desk.AgentStatus
import com.scalper.bot.desk.AgentStyle
import com.scalper.bot.desk.Allocation
import com.scalper.bot.desk.BookLevel
import com.scalper.bot.desk.Consensus
import com.scalper.bot.desk.Correlation
import com.scalper.bot.desk.DataQuality
import com.scalper.bot.desk.Department
import com.scalper.bot.desk.DeskAdvisor
import com.scalper.bot.desk.DeskAgent
import com.scalper.bot.desk.DeskCodec
import com.scalper.bot.desk.DeskReplay
import com.scalper.bot.desk.DeskReport
import com.scalper.bot.desk.DeskScan
import com.scalper.bot.desk.DeskSync
import com.scalper.bot.desk.FillModel
import com.scalper.bot.desk.FillQuote
import com.scalper.bot.desk.LabConfig
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.Outcome
import com.scalper.bot.desk.OutcomeSource
import com.scalper.bot.desk.Performance
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.desk.RegimeReading
import com.scalper.bot.desk.ShadowBook
import com.scalper.bot.desk.SignalMode
import com.scalper.bot.desk.StyleParams
import com.scalper.bot.desk.TradingDesk
import com.scalper.bot.desk.WalkForward
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class DeskLiveTest {
    private val params = StyleParams(8, 30, 0.0, 1.0, 2.0, 5)
    private val agent = DeskAgent("day_trend", AgentStyle.TREND_FOLLOWING, params, AgentStatus.PROBATION, 0L)

    private fun walk(n: Int, seed: Long, drift: Double = 0.0004): Series {
        val r = java.util.Random(seed)
        var p = 100.0
        val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n)
        for (i in 0 until n) {
            o[i] = p
            p *= 1.0 + (r.nextDouble() - 0.5) * 0.012 + drift * Math.sin(i / 40.0)
            c[i] = p
            h[i] = max(o[i], c[i]) * (1.0 + r.nextDouble() * 0.002)
            l[i] = min(o[i], c[i]) * (1.0 - r.nextDouble() * 0.002)
        }
        return Series(LongArray(n) { it * 300_000L }, o, h, l, c, DoubleArray(n) { 800.0 + r.nextDouble() * 400.0 })
    }

    private fun liveDesk(): TradingDesk = TradingDesk(AgentStyle.values().map {
        DeskAgent("${it.department.name.lowercase()}_${it.name.lowercase()}", it, it.range.sample(java.util.Random(5L)), AgentStatus.ACTIVE, 0L)
    })

    // ---- fills ----

    private fun book(bid: Double, ask: Double, qty: Double) =
        List(5) { BookLevel(bid - it * 0.01, qty) } to List(5) { BookLevel(ask + it * 0.01, qty) }

    @Test fun deepTightBookCostsLittleAndThinBookCostsMore() {
        val (bids, asks) = book(99.99, 100.01, 10_000.0)
        val tight = FillModel.fromBook(bids, asks, 1_000.0, 0.0001)!!
        assertEquals(0.01, tight.halfSpreadPct, 0.0005)
        assertEquals(0.0, tight.impactPct, 1e-9)
        assertEquals(0.01, tight.fundingPctPer8h, 1e-9)
        val (tb, ta) = book(99.99, 100.01, 2.0)
        val thin = FillModel.fromBook(tb, ta, 5_000.0, null)!!
        assertTrue(thin.impactPct > tight.impactPct)
        assertTrue(thin.impactPct <= 1.0)
        assertEquals(FillModel.ASSUMED_FUNDING_PCT_PER_8H, thin.fundingPctPer8h, 1e-12)
        assertTrue(thin.source.contains("assumed"))
    }

    @Test fun invalidBooksGiveNoQuote() {
        assertNull(FillModel.fromBook(emptyList(), emptyList(), 100.0, null))
        assertNull(FillModel.fromBook(listOf(BookLevel(101.0, 1.0)), listOf(BookLevel(100.0, 1.0)), 100.0, null))
        assertNull(FillModel.fromBook(listOf(BookLevel(Double.NaN, 1.0)), listOf(BookLevel(100.0, 1.0)), 100.0, null))
    }

    private fun roundTrip(fill: FillQuote?): Double {
        val book = ShadowBook()
        val a = mapOf(agent.id to agent)
        val sig = AgentSignal(agent.id, agent.style, Department.DAY_TRADING, 1, 60, 1.0, SignalMode.FORWARD_ONLY, MarketRegime.TRENDING)
        book.open("BTCUSDT", listOf(sig), a, 0L, 100.0, 300_000L, 1L, fill)
        val flat = Series(LongArray(5) { (1 + it) * 300_000L }, DoubleArray(5) { 100.0 }, DoubleArray(5) { if (it == 4) 100.6 else 100.3 }, DoubleArray(5) { 99.8 },
            // The last close is in profit: the holding limit only closes winning trades.
            DoubleArray(5) { if (it == 4) 100.5 else 100.0 }, DoubleArray(5) { 1.0 })
        return book.resolve("BTCUSDT", flat).single().pct
    }

    @Test fun liveQuotesAndFundingOnlyMakeForwardResultsWorse() {
        val base = roundTrip(null)
        val costly = roundTrip(FillQuote(0.05, 0.05, 0.01, "test"))
        assertTrue("wider spread must cost more", costly < base)
        val cheap = roundTrip(FillQuote(0.0, 0.0, 0.0, "test"))
        assertEquals("a better-than-default book never improves on the backtester default", base, cheap, 1e-9)
        val fundedLong = roundTrip(FillQuote(0.0, 0.0, 0.5, "test"))
        assertTrue("positive funding is paid by longs", fundedLong < base)
        val receivedLong = roundTrip(FillQuote(0.0, 0.0, -0.5, "test"))
        assertTrue("negative funding is received by longs", receivedLong > base)
    }

    @Test fun fillCostsSurviveARestart() {
        val book = ShadowBook()
        val sig = AgentSignal(agent.id, agent.style, Department.DAY_TRADING, 1, 60, 1.0, SignalMode.FORWARD_ONLY, MarketRegime.TRENDING)
        book.open("BTCUSDT", listOf(sig), mapOf(agent.id to agent), 0L, 100.0, 300_000L, 1L, FillQuote(0.04, 0.03, 0.02, "t"))
        val back = ShadowBook.decode(book.encode()).openPositions().single()
        assertEquals(0.07, back.slipPct, 1e-12)
        assertTrue(back.fundingPctPerBar > 0.0)
        // Old saved files without the two new columns still load.
        val old = book.encode().lines().first { it.startsWith("P") }.split('\t').take(13).joinToString("\t")
        assertEquals(-1.0, ShadowBook.decode(old).openPositions().single().slipPct, 0.0)
    }

    // ---- data quality ----

    private fun clean(n: Int = 120): Series = walk(n, 3L)

    @Test fun cleanFreshDataPasses() {
        val s = clean()
        assertTrue(DataQuality.check(s, 300_000L, s.t[s.size - 1] + 60_000L).ok)
    }

    @Test fun staleGappedMalformedAndEmptyDataAreRefused() {
        val s = clean()
        val now = s.t[s.size - 1] + 60_000L
        assertFalse(DataQuality.check(s, 300_000L, now + 3_600_000L).ok)
        val gapped = Series(LongArray(s.size) { s.t[it] + if (it > 100) 300_000L else 0L }, s.o, s.h, s.l, s.c, s.v)
        assertTrue(DataQuality.check(gapped, 300_000L, gapped.t.last()).issues.any { it.contains("gap") })
        val bad = Series(s.t, s.o.copyOf(), s.h.copyOf(), s.l.copyOf(), s.c.copyOf(), s.v)
        bad.h[s.size - 5] = bad.l[s.size - 5] - 1.0
        assertTrue(DataQuality.check(bad, 300_000L, now).issues.any { it.contains("malformed") })
        val nan = Series(s.t, s.o, s.h, s.l, s.c.copyOf().also { it[s.size - 3] = Double.NaN }, s.v)
        assertFalse(DataQuality.check(nan, 300_000L, now).ok)
        val dead = Series(s.t, s.o, s.h, s.l, s.c, DoubleArray(s.size))
        assertTrue(DataQuality.check(dead, 300_000L, now).issues.any { it.contains("volume") })
        assertFalse(DataQuality.check(s.slice(0, 20), 300_000L, now).ok)
    }

    // ---- correlation, allocation, advice ----

    @Test fun echoedVotesAreDownWeightedAndIndependentOnesAreNot() {
        val a = IntArray(100) { if (it % 7 == 0) 1 else 0 }
        val b = a.copyOf()
        val c = IntArray(100) { if (it % 11 == 3) -1 else 0 }
        val ind = Correlation.independence(mapOf("a" to a, "b" to b, "c" to c))
        assertEquals(0.5, ind.getValue("a"), 1e-9)
        assertEquals(0.5, ind.getValue("b"), 1e-9)
        assertTrue(ind.getValue("c") > 0.9)
        assertEquals(1.0, Correlation.independence(mapOf("x" to IntArray(10), "y" to IntArray(10))).getValue("x"), 1e-9)
        assertEquals(1.0, Correlation.independence(mapOf("solo" to a)).getValue("solo"), 1e-9)
    }

    @Test fun allocationOnlyRewardsActiveAgentsWithVerifiedEdge() {
        val good = Performance.fromPcts("a", List(40) { if (it % 4 == 0) -0.4 else 0.5 })
        val bad = Performance.fromPcts("a", List(40) { if (it % 2 == 0) -1.0 else 0.2 })
        val active = agent.copy(status = AgentStatus.ACTIVE)
        assertEquals(0.0, Allocation.weight(agent, good), 0.0)
        assertEquals(0.0, Allocation.weight(active.copy(status = AgentStatus.SUSPENDED), good), 0.0)
        val wg = Allocation.weight(active, good)
        val wb = Allocation.weight(active, bad)
        assertTrue(wg > wb)
        assertTrue(wg in 0.1..1.0 && wb in 0.1..1.0)
    }

    private fun scanWith(direction: Int, voters: Int, agreement: Double): DeskScan {
        val sigs = List(voters) { AgentSignal("a$it", AgentStyle.TREND_FOLLOWING, Department.DAY_TRADING, direction, 60, 1.0, SignalMode.LIVE_ELIGIBLE, MarketRegime.TRENDING) }
        return DeskScan("BTCUSDT", RegimeReading(MarketRegime.TRENDING, 0.0, 0.0, 0.0, ""), sigs, emptyList(), Consensus(direction, agreement, voters), emptyMap())
    }

    @Test fun deskAdviceOnlyResizesWithinHardBounds() {
        val w = (0 until 5).associate { "a$it" to 1.0 }
        val agree = DeskAdvisor.vote(1, scanWith(1, 3, 0.9), w)
        assertTrue(agree.sizeFactor > 1.0 && agree.sizeFactor <= DeskAdvisor.MAX_FACTOR)
        val oppose = DeskAdvisor.vote(1, scanWith(-1, 3, 0.9), w)
        assertTrue(oppose.sizeFactor < 1.0 && oppose.sizeFactor >= DeskAdvisor.MIN_FACTOR)
        assertTrue("a size factor is never zero, so the desk cannot block a trade", oppose.sizeFactor > 0.0)
        assertEquals(1.0, DeskAdvisor.vote(1, scanWith(0, 0, 0.0), w).sizeFactor, 0.0)
        assertEquals(1.0, DeskAdvisor.vote(1, scanWith(1, 1, 1.0), w).sizeFactor, 0.0) // one voter is not a consensus
        assertEquals(1.0, DeskAdvisor.vote(1, scanWith(1, 3, 0.9), emptyMap()).sizeFactor, 0.0) // no verified weight
        assertEquals(1.0, DeskAdvisor.vote(0, scanWith(1, 3, 0.9), w).sizeFactor, 0.0)
    }

    // ---- lab guards ----

    @Test fun theBarRisesWithTheNumberOfVariantsTried() {
        val cfg = LabConfig()
        assertTrue(cfg.requiredSealedPf(48) > cfg.minSealedPf)
        assertTrue(cfg.requiredSealedPf(5000) > cfg.requiredSealedPf(48))
        val s = walk(900, 11L)
        val first = AgentLab.research("x", AgentStyle.TREND_FOLLOWING, s, 1L, cfg, priorTrials = 0)
        val later = AgentLab.research("x", AgentStyle.TREND_FOLLOWING, s, 1L, cfg, priorTrials = 4000)
        assertTrue(later.requiredPf > first.requiredPf)
        assertEquals(48 + 4000, later.trials)
    }

    @Test fun researchRecordsHowManyVariantsEachAgentHasTried() {
        val desk = TradingDesk()
        desk.research(walk(900, 4L), 10L)
        assertTrue(desk.agents().all { it.trials >= 48 })
        val before = desk.agents().map { it.trials }
        desk.research(walk(900, 5L), 20L)
        val after = desk.agents().map { it.trials }
        assertTrue(after.zip(before).all { (a, b) -> a >= b })
    }

    @Test fun regimeResearchIsTaggedAndDeterministic() {
        val s = walk(900, 12L)
        val a = AgentLab.researchRegime("x", AgentStyle.TREND_FOLLOWING, null, null, MarketRegime.TRENDING, s, 3L)
        val b = AgentLab.researchRegime("x", AgentStyle.TREND_FOLLOWING, null, null, MarketRegime.TRENDING, s, 3L)
        assertEquals(MarketRegime.TRENDING, a.regime)
        assertEquals(a.verdict, b.verdict)
        assertEquals(a.chosen, b.chosen)
        assertEquals(0, a.tried - 40)
    }

    @Test fun ensembleResearchIsDeterministicAndOnlyPromotesThroughTheSameTests() {
        val s = walk(900, 13L)
        val a = AgentLab.researchEnsemble("e", AgentStyle.BREAKOUT, AgentStyle.PULLBACK, s, 9L)
        val b = AgentLab.researchEnsemble("e", AgentStyle.BREAKOUT, AgentStyle.PULLBACK, s, 9L)
        assertEquals(a.verdict, b.verdict)
        assertEquals(a.promoted, b.promoted)
        if (a.promoted) {
            assertNotNull(a.partnerParams)
            assertTrue(a.sealed!!.profitFactor >= a.requiredPf)
        } else {
            assertNull(a.chosen)
        }
    }

    @Test fun deskEnsemblePassDoesNotAddAgentsThatDidNotPass() {
        val desk = TradingDesk()
        val s = walk(900, 14L)
        desk.research(s, 1L)
        val before = desk.agents().size
        val results = desk.researchEnsembles(s, 2L)
        val added = desk.agents().count { it.partner != null }
        assertEquals(before + added, desk.agents().size)
        assertEquals(results.count { it.promoted }, added)
        desk.agents().filter { it.partner != null }.forEach { assertEquals(AgentStatus.PROBATION, it.status) }
    }

    // ---- walk-forward ----

    @Test fun walkForwardNeedsEnoughData() {
        assertFalse(WalkForward.check(agent, params, walk(100, 1L)).decayed)
    }

    @Test fun frozenRulesThatLoseOnFreshDataAreCaughtAndDemoted() {
        val s = walk(1000, 6L)
        val bad = StyleParams(3, 9, 0.0, 0.05, 6.0, 30) // a 0.05% stop against a 6% target stops out almost every time
        val a = DeskAgent("bad", AgentStyle.TREND_FOLLOWING, bad, AgentStatus.ACTIVE, 0L)
        val r = WalkForward.check(a, bad, s)
        assertTrue("expected a decayed verdict, got ${r.summary}", r.decayed)
        val desk = TradingDesk(listOf(a))
        val raised = desk.revalidate(s, 99L)
        assertEquals("DEMOTED", raised.single().kind)
        assertEquals(AgentStatus.PROBATION, desk.agents().single().status)
        assertEquals(0.0, desk.allocations().getValue("bad"), 0.0)
    }

    @Test fun revalidationLeavesNonActiveAgentsAlone() {
        val s = walk(1000, 6L)
        val desk = TradingDesk(listOf(agent.copy(status = AgentStatus.PROBATION), agent.copy(id = "u", params = null, status = AgentStatus.UNPROVEN)))
        assertTrue(desk.revalidate(s, 1L).isEmpty())
    }

    // ---- persistence ----

    @Test fun regimeParamsPartnersAndTrialsSurviveARestart() {
        val a = agent.copy(
            status = AgentStatus.ACTIVE, regimeParams = mapOf(MarketRegime.TRENDING to StyleParams(5, 20, 0.0, 0.8, 1.6, 40)),
            partner = AgentStyle.PULLBACK, partnerParams = StyleParams(7, 40, 35.0, 0.9, 1.9, 60), trials = 250
        )
        val back = DeskCodec.decode(DeskCodec.encode(TradingDesk(listOf(a)))).agents().first { it.id == a.id }
        assertEquals(a.regimeParams, back.regimeParams)
        assertEquals(AgentStyle.PULLBACK, back.partner)
        assertEquals(a.partnerParams, back.partnerParams)
        assertEquals(250, back.trials)
        // A file from before these fields existed still loads.
        val oldLine = "A\tday_trend\tTREND_FOLLOWING\t8,30,0.0,1.0,2.0,5\tACTIVE\t0\t0\tnote"
        val old = DeskCodec.decode(oldLine).agents().first { it.id == "day_trend" }
        assertTrue(old.regimeParams.isEmpty() && old.partner == null && old.trials == 0)
    }

    @Test fun anEnsembleDoesNotHideItsPrimaryStyleFromTheDeskOnReload() {
        val e = DeskAgent("ensemble_breakout_pullback", AgentStyle.BREAKOUT, params, AgentStatus.PROBATION, 0L, partner = AgentStyle.PULLBACK, partnerParams = params)
        val back = DeskCodec.decode(DeskCodec.encode(TradingDesk(listOf(e))))
        assertEquals(1, back.agents().count { it.partner != null })
        assertEquals(AgentStyle.values().size, back.agents().count { it.partner == null })
    }

    // ---- scan side effects, replay, sync ----

    @Test fun peekingDoesNotChangeTheSharedBoard() {
        val s = walk(500, 8L)
        val desk = liveDesk()
        desk.scan("ETHUSDT", s.slice(0, 450), 1L, post = false)
        assertNull(desk.regimeOf("ETHUSDT"))
        assertTrue(desk.intelligence("ETHUSDT", 1L).isEmpty())
        desk.scan("ETHUSDT", s.slice(0, 450), 1L)
        assertNotNull(desk.regimeOf("ETHUSDT"))
    }

    @Test fun scanWeightsStayPositiveAndNeverExceedTheRawWeight() {
        val s = walk(900, 21L)
        val desk = liveDesk()
        for (n in 300..900 step 7) {
            desk.scan("BTCUSDT", s.slice(0, n), n * 300_000L, post = false).signals.forEach {
                assertTrue(it.independence > 0.0 && it.independence <= 1.0)
                assertTrue(it.weight > 0.0)
                assertNotNull(it.params)
            }
        }
    }

    @Test fun replayRunsOnACopyAndLeavesTheLiveDeskAlone() {
        val s = walk(900, 21L)
        val live = liveDesk()
        val before = DeskCodec.encode(live)
        val copy = DeskCodec.decode(before)
        val r = DeskReplay.run(copy, "BTCUSDT", s, from = 250)
        assertTrue(r.steps > 500)
        assertTrue(r.opened > 0)
        assertTrue(r.closed <= r.opened)
        assertEquals(r.agents.sumOf { it.trades }, r.closed)
        assertEquals(before, DeskCodec.encode(live))
        assertTrue(r.note.contains("In-sample"))
    }

    @Test fun cloudCopyWinsOnlyWhenItHoldsMoreVerifiedEvidence() {
        val small = "A\ta\tTREND_FOLLOWING\t-\tUNPROVEN\t0\t0\tn\n"
        val mid = DeskCodec.encode(TradingDesk(listOf(agent)).also { d ->
            repeat(5) { d.record(Outcome(agent.id, it.toLong(), 0.2, "TP", MarketRegime.TRENDING, OutcomeSource.SHADOW), it.toLong()) }
        })
        val big = DeskCodec.encode(TradingDesk(listOf(agent)).also { d ->
            repeat(30) { d.record(Outcome(agent.id, it.toLong(), 0.2, "TP", MarketRegime.TRENDING, OutcomeSource.SHADOW), it.toLong()) }
        })
        assertTrue(DeskSync.adoptCloud(small, mid))
        assertTrue(DeskSync.adoptCloud(mid, big))
        assertFalse(DeskSync.adoptCloud(big, mid))
        assertFalse(DeskSync.adoptCloud(mid, mid))
        assertFalse(DeskSync.adoptCloud(mid, null))
        assertTrue(DeskSync.adoptCloud(null, mid))
        assertEquals(0, DeskSync.score("garbage"))
    }

    @Test fun regimeDetectorStillReadsTheDeskSeries() {
        assertNotNull(RegimeDetector.detect(walk(300, 2L)))
    }

    @Test fun curvesAreCumulativeVerifiedOnlyAndTrimmed() {
        val o = listOf(
            Outcome("a", 1L, 1.0, "TP", MarketRegime.TRENDING, OutcomeSource.SHADOW),
            Outcome("a", 2L, -0.5, "SL", MarketRegime.TRENDING, OutcomeSource.SHADOW),
            Outcome("a", 3L, 9.0, "TP", MarketRegime.TRENDING, OutcomeSource.SEALED_TEST),
            Outcome("b", 4L, 2.0, "TP", MarketRegime.TRENDING, OutcomeSource.LIVE)
        )
        assertEquals(listOf(1.0, 0.5), DeskReport.curve(o, "a"))
        assertEquals(listOf(0.5), DeskReport.curve(o, "a", max = 1))
        assertTrue(DeskReport.curve(o, "nobody").isEmpty())
    }

    @Test fun dailyReportSummarisesTheLastDayAndNamesLifecycleChanges() {
        val now = 10 * DeskReport.DAY_MS
        val desk = TradingDesk(listOf(agent))
        desk.record(Outcome(agent.id, now - 1000, 0.8, "TP", MarketRegime.TRENDING, OutcomeSource.SHADOW), now)
        desk.record(Outcome(agent.id, now - 5 * DeskReport.DAY_MS, 5.0, "TP", MarketRegime.TRENDING, OutcomeSource.SHADOW), now)
        val ev = listOf(com.scalper.bot.desk.DeskEvent(now - 10, "day_trend", "SUSPENDED", "x"), com.scalper.bot.desk.DeskEvent(now - 3 * DeskReport.DAY_MS, "old", "PROMOTED", "x"))
        val text = DeskReport.daily(now, desk.leaderboard(), desk.departments(), ev, desk.outcomes())
        assertTrue(text, text.contains("1 forward trades closed"))
        assertTrue(text.contains("day_trend suspended"))
        assertFalse(text.contains("old promoted"))
        assertTrue(DeskReport.daily(now, emptyList(), emptyList(), emptyList(), emptyList()).contains("No verified forward trades"))
    }
}
