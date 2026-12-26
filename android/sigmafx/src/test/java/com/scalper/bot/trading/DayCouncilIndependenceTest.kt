package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class DayCouncilIndependenceTest {
    private val atlas = DayTradingBotPersona.ATLAS
    private val vega = DayTradingBotPersona.VEGA
    private val vector = DayTradingBotPersona.VECTOR
    private val lyra = DayTradingBotPersona.LYRA
    private val sage = DayTradingBotPersona.SAGE

    private fun geo(sl: Double = 1.0, rr: Double = 2.0) = DayGeometry(sl, sl * rr, "target is ${rr}R")

    private fun setup(bot: DayTradingBotPersona, dir: Int, sl: Double = 1.0, rr: Double = 2.0) =
        DeptSignal(TradingDept.DAY, dir, 80, sl * rr, sl, 1L, listOf("dedicated"), listOf("own setup reasoning"), bot.botId, bot.displayName)

    private fun view(
        bot: DayTradingBotPersona, dir: Int, conviction: Int, trigger: Boolean = false,
        geometry: DayGeometry? = geo(), dedicated: Boolean = false, tags: List<String> = emptyList()
    ) = DayBotView(
        bot, dir, conviction, trigger, tags, listOf("${bot.displayName} evidence"), emptyList(), geometry,
        if (dedicated) setup(bot, dir, geometry?.slPercent ?: 1.0, geometry?.rewardRisk ?: 2.0) else null
    )

    private fun none(bot: DayTradingBotPersona) = DayBotView(bot, 0, 0, false, emptyList(), emptyList(), emptyList(), waitingFor = "nothing yet")

    @Test
    fun fiveBotsHaveDifferentiatedResponsibilitiesAndWeightsThatSumToOne() {
        assertEquals("Higher-timeframe market structure and directional bias", atlas.strategy)
        assertEquals("Liquidity sweeps, inducement and liquidity targets", vega.strategy)
        assertEquals("Breakouts, displacement and retest confirmation", vector.strategy)
        assertEquals("Session timing, opening ranges and institutional cycles", lyra.strategy)
        assertEquals("Fundamental context, regime assessment and independent validation", sage.strategy)
        assertEquals(5, DayCouncil.analysts.map { it.bot }.toSet().size)
        assertEquals(1.0, DayCouncil.WEIGHTS.values.sum(), 1e-9)
        assertEquals(DayTradingBotPersona.values().toSet(), DayCouncil.WEIGHTS.keys)
    }

    @Test
    fun aCredibleDissentBlocksALoneSetupAndEveryBotExplainsItsOwnEvidence() {
        val views = listOf(view(atlas, -1, 80, trigger = true), none(vega), view(vector, 1, 75, trigger = true, dedicated = true), none(lyra), none(sage))
        val out = DayCouncil.decide(views, 1L)
        assertNull(out.signal)
        val byId = DayCouncil.assessments(views, out.report.direction).associateBy { it.botId }
        assertEquals(-1, out.report.direction)
        assertEquals("REJECTED", byId.getValue("day_vector").status)
        assertTrue(byId.getValue("day_vector").detail.contains("Vector evidence"))
        assertEquals("QUALIFIED", byId.getValue("day_atlas").status)
        assertEquals("WAITING", byId.getValue("day_vega").status)
    }

    @Test
    fun aBotsStatusNeverDependsOnWhatAnotherBotDecided() {
        val vectorView = view(vector, 1, 75, trigger = true)
        val alone = DayCouncil.assessments(listOf(vectorView), 1).single()
        val withSilentColleagues = DayCouncil.assessments(listOf(none(atlas), none(vega), vectorView, none(lyra), none(sage)), 1).first { it.botId == "day_vector" }
        assertEquals(alone, withSilentColleagues)
        assertEquals("QUALIFIED", alone.status)
        assertEquals(DayCouncil.weight(vector), alone.weight, 1e-12)
    }

    @Test
    fun minutesShowEachBotsOwnViewAndTheWeightedArithmetic() {
        val views = listOf(view(atlas, 1, 85, trigger = true), view(vega, 1, 70, trigger = true), none(vector), none(lyra), view(sage, 1, 70))
        val out = DayCouncil.decide(views, 1L)
        val d = DeptDecision(out.signal, "n", emptyList(), DayCouncil.assessments(views, out.report.direction), out.report)
        val text = DayCouncilMinutes.of(d)
        assertTrue(text, text.startsWith("Day council:"))
        assertTrue(text.contains("Weighted score long"))
        DayTradingBotPersona.values().forEach { assertTrue(text, text.contains(it.displayName)) }
        assertTrue(DayCouncilMinutes.of(DeptDecision(null, "plain note")) == "plain note")
        assertTrue(DayCouncilMinutes.of(d, maxLineChars = 30).lines().drop(2).all { it.length <= 30 })
    }

    // ---- the analysts on real candles -------------------------------------------------------------------------------

    private fun series(n: Int, seed: Long): Series {
        val barMs = 900_000L
        val r = Random(seed)
        val drift = (r.nextDouble() - 0.5) * 0.001
        var price = 100.0
        val t = LongArray(n); val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n); val v = DoubleArray(n)
        for (i in 0 until n) {
            t[i] = 1_700_000_000_000L / barMs * barMs + i * barMs
            o[i] = price
            price *= 1.0 + drift + r.nextGaussian() * 0.003
            c[i] = price
            h[i] = maxOf(o[i], c[i]) * (1.0 + Math.abs(r.nextGaussian()) * 0.002)
            l[i] = minOf(o[i], c[i]) * (1.0 - Math.abs(r.nextGaussian()) * 0.002)
            v[i] = 100.0 + Math.abs(r.nextGaussian()) * 200.0
        }
        return Series(t, o, h, l, c, v)
    }

    @Test
    fun analystsAreIndependentOfEachOtherAndOfTheirOrder() {
        for (seed in 1L..25L) {
            val read = DayMarketRead(series(600, seed))
            val forward = DayCouncil.analysts.map { it.assess(read, emptySet()) }
            val reversed = DayCouncil.analysts.reversed().map { it.assess(read, emptySet()) }.reversed()
            val fresh = DayCouncil.analysts.map { it.assess(DayMarketRead(series(600, seed)), emptySet()) }
            assertEquals(forward, reversed)
            assertEquals(forward, fresh)
            forward.forEach {
                assertTrue(it.conviction in 0..100)
                assertTrue(it.direction in -1..1)
                assertTrue(it.direction != 0 || (it.conviction == 0 && !it.trigger))
            }
            assertFalse(forward.first { it.bot == sage }.trigger)
        }
    }

    @Test
    fun theDepartmentDecisionIsConsistentWithTheIndependentViews() {
        var signals = 0
        for (seed in 1L..300L) {
            val s = series(600, seed)
            val d = DayTradingSquad.evaluate(s)
            val report = d.council!!
            assertEquals(5, d.botAssessments.size)
            assertEquals(5, d.botAssessments.map { it.botId }.toSet().size)
            assertEquals(16, d.personaVotes.size)
            val sig = d.signal ?: continue
            signals++
            assertEquals(sig.score, report.consensus)
            assertTrue(report.consensus >= DayCouncil.MIN_CONSENSUS)
            assertTrue(sig.slPercent <= DayTradingBotPersona.values().first { it.botId == sig.botId }.maxStopPct)
            assertTrue(sig.tpPercent / sig.slPercent >= DayTradingBotPersona.values().first { it.botId == sig.botId }.minRewardRisk - 1e-9)
            assertEquals(sig.botName, report.owner)
            val owner = d.botAssessments.first { it.botId == sig.botId }
            assertEquals("QUALIFIED", owner.status)
            assertEquals(sig.direction, owner.direction)
            // No dissenting bot is reported as qualified.
            d.botAssessments.filter { it.direction == -sig.direction && it.conviction >= DayCouncil.MIN_SUPPORT_CONVICTION }
                .forEach { assertEquals("REJECTED", it.status) }
        }
        assertTrue("expected the council to produce signals on random walks, got $signals", signals > 0)
    }

    @Test
    fun pausedTagsAreIgnoredByTheAnalysts() {
        for (seed in 1L..40L) {
            val read = DayMarketRead(series(600, seed))
            val paused = setOf("htf_bias", "bos", "choch", "htf_liquidity_sweep", "fvg_retest", "order_block", "session_sweep")
            DayCouncil.analysts.map { it.assess(read, paused) }.forEach { v -> assertTrue(v.tags.none { it in paused }) }
        }
    }

    @Test
    fun shortHistoryLeavesEveryBotWaiting() {
        val d = DayTradingSquad.evaluate(series(50, 3L))
        assertNull(d.signal)
        assertEquals(5, d.botAssessments.size)
        assertTrue(d.botAssessments.all { it.status == "WAITING" })
    }
}
