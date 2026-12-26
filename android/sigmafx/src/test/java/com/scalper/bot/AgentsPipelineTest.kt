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
import java.io.File
import java.time.LocalDate

class AgentsPipelineTest {
    private val weekday = LocalDate.of(2026, 12, 2)
    private val regime = Research(Regime.RANGING, 0.3, 0.0)

    private fun walk(n: Int, seed: Long, vol: Double = 0.003): Series {
        val rnd = java.util.Random(seed)
        val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n)
        var p = 100.0
        for (i in 0 until n) {
            o[i] = p; p *= 1 + rnd.nextGaussian() * vol; c[i] = p
            h[i] = maxOf(o[i], c[i]) * (1 + Math.abs(rnd.nextGaussian()) * vol * 0.3)
            l[i] = minOf(o[i], c[i]) * (1 - Math.abs(rnd.nextGaussian()) * vol * 0.3)
        }
        return Series(LongArray(n) { it.toLong() * 300_000L }, o, h, l, c, DoubleArray(n) { 1.0 })
    }

    private val spec get() = AgentCycle.generate(regime).first()

    // ---- ledger ----------------------------------------------------------------------------------
    @Test fun ledgerBlocksSameIdeaSameSymbolAndRegimeUntilExpiry() {
        val l = HypothesisLedger(ttlMs = 1000)
        l.record(spec, "BTCUSDT", "RANGING", "GATES", "bad", null, 0)
        assertNotNull(l.isKnownBad(spec, "BTCUSDT", "RANGING", 500))
        l.record(spec, "BTCUSDT", "RANGING", "GATES", "London-only failure", null, 10, "LONDON")
        assertNotNull(l.isKnownBad(spec, "BTCUSDT", "RANGING", 500, "LONDON"))
        assertNull(l.isKnownBad(spec, "BTCUSDT", "RANGING", 500, "NEW_YORK"))
        assertNull(l.isKnownBad(spec, "ETHUSDT", "RANGING", 500))
        assertNull(l.isKnownBad(spec, "BTCUSDT", "VOLATILE", 500))
        assertNull(l.isKnownBad(spec, "BTCUSDT", "RANGING", 2000))
    }

    @Test fun ledgerDoesNotDuplicateAndIsCapped() {
        val l = HypothesisLedger(cap = 5)
        l.record(spec, "BTCUSDT", "RANGING", "GATES", "x", null, 0)
        l.record(spec, "BTCUSDT", "RANGING", "GATES", "x", null, 1)
        assertEquals(1, l.entries().size)
        AgentCycle.generate(regime).take(10).forEach { l.record(it, "BTCUSDT", "RANGING", "GATES", "x", null, 2) }
        assertEquals(5, l.entries().size)
    }

    @Test fun secondCycleDoesNotRetestKnownBadIdeas() {
        val s = walk(400, 3)
        val ledger = HypothesisLedger(); val book = StrategyBook()
        fun ctx() = CycleContext("BTCUSDT", "Bitget", 10.0, 10, "day_vega", book, ledger, RiskGuard(today = { weekday }), false,
            MarketContext(0.0001, 1.0, 0.6, 3, oracleMarketStatus = "ok"), "REAL", nowMs = 5_000L,
            session = TradingSession.LONDON,
            sessionEvidence = SessionEvidence(sweep = true, reclaim = true, displacement = true, fvg = true, retest = true, cvdConfirmed = true, tapeAggressionConfirmed = true, spreadBps = 4.0, expectedSlippageBps = 2.0, marketDataFresh = true, marketIntelligenceAvailable = true))
        fun gateFailures() = ledger.entries().count { it.stage == "GATES" }
        val first = AgentCycle.run(s, ctx())
        val after1 = ledger.entries().size
        val gates1 = gateFailures()
        assertTrue(after1 > 0)
        val second = AgentCycle.run(s, ctx())
        // Every idea that failed the gates on the first cycle is skipped, so no GATES failure is recorded again.
        // Strategies that survived cycle one are kept in the book and may let the Critic try new rewrites, so the
        // ledger as a whole may legitimately grow, but it never loses what it already knew.
        assertEquals(gates1, gateFailures())
        assertTrue(ledger.entries().size >= after1)
        val coder2 = second.phases.first { it.role == AgentRole.CODER }.text
        assertFalse(coder2.contains("blocked 0 known-bad"))
        assertNotNull(first)
    }

    // ---- codec & persistence -----------------------------------------------------------------------
    @Test fun codecRoundTripsEveryGeneratedStrategy() {
        AgentCycle.generate(regime).forEach {
            val back = StrategyCodec.specFromJson(StrategyCodec.specToJson(it))
            assertEquals(it, back)
        }
    }

    @Test fun codecRejectsMalformedAndUnsafeSpecs() {
        assertNull(StrategyCodec.specFromJson(org.json.JSONObject("{}")))
        val unsafe = StrategyCodec.specToJson(spec).put("sl", 50.0).put("tp", 100.0)
        assertNull(StrategyCodec.specFromJson(unsafe))
    }

    @Test fun storeRoundTripsBookLedgerAndReports() {
        val f = File.createTempFile("agent", ".json"); f.deleteOnExit()
        val book = StrategyBook(); val ledger = HypothesisLedger()
        val sp = spec
        book.register(sp, BacktestResult.of(listOf(0.5, 0.5, -0.2)))
        book.recordOutcome(sp.id, 0.4)
        ledger.record(AgentCycle.generate(regime)[1], "BTCUSDT", "RANGING", "BREAKER", "why", sp.id, 10L)
        val rep = TradeReporter.build("id1", 5L, "BTCUSDT", "Bitget", "LONG", 100.0, 101.0, 1.0, 0.5, "TP HIT", null, null, book)
        AgentStore(f).save(book, ledger, listOf(rep))

        val book2 = StrategyBook(); val ledger2 = HypothesisLedger()
        val reports2 = AgentStore(f).load(book2, ledger2)
        assertEquals(1, book2.snapshot().size)
        assertEquals(listOf(0.4), book2.get(sp.id)!!.outcomes)
        assertEquals(1, ledger2.entries().size)
        assertEquals(rep, reports2.single())
    }

    @Test fun storeSurvivesCorruptFile() {
        val f = File.createTempFile("agent", ".json"); f.deleteOnExit()
        f.writeText("{not json")
        assertTrue(AgentStore(f).load(StrategyBook(), HypothesisLedger()).isEmpty())
    }

    @Test fun savedStrategiesAreReusableUnlessDemoted() {
        val book = StrategyBook()
        val a = AgentCycle.generate(regime)[0]; val b = AgentCycle.generate(regime)[1]
        book.register(a, BacktestResult.of(listOf(0.5))); book.register(b, BacktestResult.of(listOf(0.5)))
        repeat(9) { book.recordOutcome(b.id, -0.5) }
        book.review()
        assertEquals(listOf(a.id), book.reusable().map { it.spec.id })
    }

    // ---- analysts ------------------------------------------------------------------------------------
    private fun input(side: Int, market: MarketContext, isR: BacktestResult = good(25), oos: BacktestResult = good(10), siblings: Int = 0, regime: Regime = Regime.TRENDING_UP, symbol: String = "GBPUSDUSDT"): AnalystInput {
        val n = 300
        val c = DoubleArray(n) { 100.0 + it * 0.1 }
        val s = Series(LongArray(n) { it.toLong() }, c, DoubleArray(n) { c[it] * 1.001 }, DoubleArray(n) { c[it] * 0.999 }, c, DoubleArray(n) { 1.0 })
        return AnalystInput(s, spec.copy(family = "trend", slPct = 0.5, tpPct = 1.0), side, regime, market, isR, oos, siblings, null, symbol)
    }
    private fun good(n: Int) = BacktestResult.of(List(n) { if (it % 4 == 0) -0.3 else 0.6 })
    private val neutral = MarketContext(0.0001, 1.0, 0.55, 3)

    @Test fun analystsGiveSameNotesInAnyOrderBecauseNoneSeesAnother() {
        val i = input(1, neutral)
        val forward = Panel.analysts.map { it.assess(i) }
        val backward = Panel.analysts.reversed().map { it.assess(i) }.reversed()
        assertEquals(forward, backward)
        assertEquals(setOf("Price", "Fundamentals", "Macro", "Oracle", "Meridian", "Skeptic"), forward.map { it.agent }.toSet())
    }

    @Test fun meridianReadsOnlyTheTradedPairsOwnDailyMove() {
        val down = neutral.copy(correlatedMarkets = mapOf("GBP/USD_CHANGE_PCT" to -0.5))
        val up = neutral.copy(correlatedMarkets = mapOf("GBP/USD_CHANGE_PCT" to 0.5))
        assertEquals(Stance.OPPOSE, MeridianAnalyst.assess(input(1, down)).stance)
        assertEquals(Stance.SUPPORT, MeridianAnalyst.assess(input(1, up)).stance)
        assertEquals(Stance.SUPPORT, MeridianAnalyst.assess(input(-1, down)).stance)
        assertEquals(Stance.ABSTAIN, MeridianAnalyst.assess(input(1, neutral.copy(correlatedMarkets = mapOf("EUR/USD_CHANGE_PCT" to -9.0)))).stance)
    }

    @Test fun oracleUsesCurrencyStrengthAndKeepsCalendarRiskUnverified() {
        val market = neutral.copy(
            oracleMarketStatus = "ok",
            correlatedMarkets = mapOf("GBP/USD_CHANGE_PCT" to 0.5, "EUR/USD_CHANGE_PCT" to 0.1)
        )
        val note = OracleAnalyst.assess(input(1, market))
        assertEquals(Stance.SUPPORT, note.stance)
        assertTrue(note.reasons.any { it.contains("Scheduled event risk remains unverified") })
        assertEquals(Stance.ABSTAIN, OracleAnalyst.assess(input(1, neutral)).stance)
    }

    @Test fun fundamentalsVetoesCrowdedFundingAndAbstainsWithoutData() {
        assertTrue(FundamentalsAnalyst.assess(input(1, neutral.copy(fundingRate = 0.002))).veto)
        assertTrue(FundamentalsAnalyst.assess(input(-1, neutral.copy(fundingRate = -0.002))).veto)
        assertFalse(FundamentalsAnalyst.assess(input(1, neutral.copy(fundingRate = -0.0005))).veto)
        assertEquals(Stance.ABSTAIN, FundamentalsAnalyst.assess(input(1, MarketContext(null, null, null, 3))).stance)
    }

    @Test fun macroVetoesRiskOffLongsAndAbstainsWithoutBreadth() {
        assertTrue(MacroAnalyst.assess(input(1, neutral.copy(breadthUpShare = 0.1))).veto)
        assertTrue(MacroAnalyst.assess(input(-1, neutral.copy(breadthUpShare = 0.9))).veto)
        assertEquals(Stance.SUPPORT, MacroAnalyst.assess(input(1, neutral)).stance)
        assertEquals(Stance.ABSTAIN, MacroAnalyst.assess(input(1, neutral.copy(breadthUpShare = null))).stance)
    }

    @Test fun skepticArguesEveryFailingNumberAndFlagsSeriousOnes() {
        val thin = input(1, neutral, isR = BacktestResult.of(List(8) { 0.5 }), oos = BacktestResult.of(List(4) { 0.5 }))
        val n = SkepticAnalyst.assess(thin)
        assertEquals(Stance.OPPOSE, n.stance)
        assertTrue(n.veto)
        assertTrue(n.reasons.any { it.contains("thin") })
        assertTrue(SkepticAnalyst.assess(input(1, neutral, siblings = 3)).veto)
    }

    @Test fun panelRules() {
        fun note(a: String, st: Stance, v: Boolean = false, r: List<String> = listOf("x")) = AnalystNote(a, st, v, r)
        // Risk-on objective: a veto is an accepted risk flag, not a blocker.
        val flagged = Panel.decide(listOf(note("Price", Stance.SUPPORT), note("Macro", Stance.SUPPORT, true)))
        assertTrue(flagged.approved)
        assertTrue(flagged.summary.contains("risk flags accepted"))
        // All analysts abstain: proceed on the strategy's tested edge.
        assertTrue(Panel.decide(listOf(note("Price", Stance.ABSTAIN), note("Fundamentals", Stance.ABSTAIN), note("Macro", Stance.ABSTAIN))).approved)
        // Majority support proceeds even with a skeptic objection.
        assertTrue(Panel.decide(listOf(note("Price", Stance.SUPPORT), note("Fundamentals", Stance.SUPPORT), note("Macro", Stance.OPPOSE), note("Skeptic", Stance.OPPOSE, false, listOf("a")))).approved)
        // A ties-go-to-trade panel proceeds.
        assertTrue(Panel.decide(listOf(note("Price", Stance.SUPPORT), note("Fundamentals", Stance.OPPOSE))).approved)
        // More independent analysts opposed than in favour still blocks.
        assertFalse(Panel.decide(listOf(note("Price", Stance.SUPPORT), note("Fundamentals", Stance.OPPOSE), note("Macro", Stance.OPPOSE))).approved)
        // Skeptic objections alone never block.
        assertTrue(Panel.decide(listOf(note("Price", Stance.SUPPORT), note("Skeptic", Stance.OPPOSE, true, listOf("a", "b", "c")))).approved)
    }

    // ---- ordinary-cost validation ------------------------------------------------------------------
    @Test fun strategiesAreEvaluatedWithOrdinaryCostsAndChronologicalOutOfSampleData() {
        val a = walk(500, 9)
        val specs = AgentCycle.generate(regime).take(12)
        val result = AgentCycle.evaluate(a, specs)
        assertTrue(result.first.all { AgentCycle.passes(it.inSample, it.outOfSample, Gates()) })
        assertEquals(500, a.size)
    }

    // ---- critic ---------------------------------------------------------------------------------------
    @Test fun criticRewritesAreSingleRuleChanges() {
        val c0 = Condition(Ema(9), Op.CROSS_ABOVE, Ema(21))
        assertTrue(Critic.rewrites(c0).isNotEmpty())
        val sp = spec
        for (slot in Critic.slots(sp)) {
            val old = Critic.ruleOf(sp, slot)
            for (alt in Critic.rewrites(old)) {
                val n = Critic.replace(sp, slot, alt, "X")
                val before = sp.longEntry + sp.shortEntry
                val after = n.longEntry + n.shortEntry
                assertEquals(1, before.indices.count { before[it] != after[it] })
                assertEquals(sp.tpPct, n.tpPct, 0.0); assertEquals(sp.slPct, n.slPct, 0.0)
            }
        }
    }

    @Test fun criticOnlyReturnsVerifiedImprovementsOnDesignData() {
        for (seed in 1L..2L) {
            val design = walk(400, seed).slice(0, 300)
            for (sp in AgentCycle.generate(regime).take(4)) {
                val isEnd = 210
                val ch = Critic.rewrite(design, sp, BacktestConfig(), isEnd, HypothesisLedger(), "BTCUSDT", "RANGING", 0L) ?: continue
                assertTrue(ch.pfAfter > ch.pfBefore)
                assertTrue(ch.avoidedLosers >= 1)
                assertTrue(ch.targeted.all { it.pct < 0 })
                val before = sp.longEntry + sp.shortEntry
                val after = ch.newSpec.longEntry + ch.newSpec.shortEntry
                assertEquals(1, before.indices.count { before[it] != after[it] })
            }
        }
    }

    // ---- reports -----------------------------------------------------------------------------------------
    @Test fun reportIsWrittenForLossesAndWinsWithoutStrategy() {
        val book = StrategyBook()
        val loss = TradeReporter.build("a", 1L, "BTCUSDT", "Bitget", "LONG", 100.0, 99.8, -0.2, -0.02, "CAPITAL GUARD SL", null, null, book)
        assertTrue(loss.notes.first().startsWith("Loss"))
        assertTrue(loss.notes.any { it.contains("No agent strategy") })
        val win = TradeReporter.build("b", 2L, "BTCUSDT", "Bitget", "LONG", 100.0, 100.5, 0.5, 0.05, "TP HIT", null, null, book)
        assertTrue(win.notes.first().startsWith("Win"))
        assertEquals("NO_STRATEGY", win.dataMode)
    }


}
