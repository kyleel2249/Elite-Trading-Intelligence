package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DayCouncilTest {
    private val good = DayGeometry(slPercent = 0.5, tpPercent = 1.5, basis = "test geometry")

    private fun view(
        bot: DayTradingBotPersona, dir: Int, conviction: Int, trigger: Boolean = true,
        tags: List<String> = listOf("bos"), geometry: DayGeometry? = good
    ) = DayBotView(bot, dir, conviction, trigger, tags, listOf("${bot.displayName} evidence"), emptyList(), geometry)

    private val atlas = DayTradingBotPersona.ATLAS
    private val vega = DayTradingBotPersona.VEGA
    private val vector = DayTradingBotPersona.VECTOR
    private val sage = DayTradingBotPersona.SAGE

    @Test fun twoCredibleSupportersWithATriggerTrade() {
        val out = DayCouncil.decide(listOf(view(atlas, 1, 90), view(vega, 1, 85)), 123L)
        val signal = assertNotNull(out.signal).let { out.signal!! }
        assertEquals(1, signal.direction)
        assertTrue("day_council" in signal.tags)
        // The owner is the supporter with the highest weight x conviction: Atlas.
        assertEquals(atlas.botId, signal.botId)
        assertEquals(atlas.displayName, out.report.owner)
        assertEquals(123L, signal.barT)
    }

    @Test fun oneGenericSupporterIsNotEnough() {
        val out = DayCouncil.decide(listOf(view(atlas, 1, 95)), 1L)
        assertNull(out.signal)
        assertTrue(out.report.outcome, out.report.outcome.contains("generic evidence needs"))
    }

    @Test fun aBotsOwnConfirmedSetupMayTradeAlone() {
        val setup = DeptSignal(TradingDept.DAY, 1, 80, 1.5, 0.5, 5L, listOf("break_retest"), listOf("retest held"), vector.botId, vector.displayName)
        val lone = view(vector, 1, 90).copy(setup = setup)
        assertNotNull(DayCouncil.decide(listOf(lone), 5L).signal)
    }

    @Test fun dissentPullsConsensusBelowTheMinimum() {
        val out = DayCouncil.decide(listOf(view(atlas, 1, 90), view(vega, 1, 90), view(sage, -1, 85)), 1L)
        assertNull(out.signal)
        assertTrue(out.report.outcome, out.report.outcome.contains("consensus"))
        assertEquals(listOf(sage.displayName), out.report.dissenters)
    }

    @Test fun weakViewsAreAbstentionsNotVotes() {
        val out = DayCouncil.decide(listOf(view(atlas, 1, 54), view(vega, -1, 40)), 1L)
        assertNull(out.signal)
        assertTrue(out.report.outcome.contains("no bot holds a credible view"))
    }

    @Test fun supportersWithoutAnEntryTriggerOnlyGiveContext() {
        val out = DayCouncil.decide(listOf(view(atlas, 1, 90, trigger = false), view(sage, 1, 90, trigger = false)), 1L)
        assertNull(out.signal)
        assertTrue(out.report.outcome.contains("no entry-grade trigger"))
    }

    @Test fun theOwnersOwnRiskPolicyCanRefuseItsOwnTrade() {
        val wide = DayGeometry(slPercent = atlas.maxStopPct + 0.5, tpPercent = 5.0, basis = "too wide")
        val out = DayCouncil.decide(listOf(view(atlas, 1, 95, geometry = wide), view(vega, 1, 60, geometry = wide)), 1L)
        assertNull(out.signal)
        assertTrue(out.report.outcome, out.report.outcome.contains("exceeds bot ceiling"))
    }

    @Test fun anotherCapableSupporterOwnsTheTradeWhenTheFirstIsRefused() {
        val wide = DayGeometry(slPercent = atlas.maxStopPct + 0.5, tpPercent = 5.0, basis = "too wide")
        val out = DayCouncil.decide(listOf(view(atlas, 1, 95, geometry = wide), view(vega, 1, 90)), 1L)
        assertEquals(vega.botId, out.signal?.botId)
    }

    @Test fun fullConfluenceIsTaggedAndScoredHigher() {
        val plain = DayCouncil.decide(listOf(view(atlas, 1, 70, tags = listOf("bos")), view(vega, 1, 70, tags = listOf("htf_liquidity_sweep"))), 1L)
        val confluent = DayCouncil.decide(listOf(
            view(atlas, 1, 70, tags = listOf("bos", "institutional_15m")),
            view(vega, 1, 70, tags = listOf("htf_liquidity_sweep")),
            view(vector, 1, 70, tags = listOf("fvg_retest"))
        ), 1L)
        assertTrue("institutional_15m" !in plain.signal!!.tags)
        assertTrue("institutional_15m" in confluent.signal!!.tags && "liquidity_fvg_confluence" in confluent.signal!!.tags)
        assertTrue(confluent.report.consensus > plain.report.consensus)
    }

    @Test fun anExactTieIsNotAnEdge() {
        val out = DayCouncil.decide(listOf(view(atlas, 1, 80), view(atlas, -1, 80)), 1L)
        assertNull(out.signal)
        assertTrue(out.report.outcome.contains("no side has an edge"))
    }

    @Test fun assessmentsExplainEachBotsOwnStatus() {
        val views = listOf(view(atlas, 1, 90), view(vega, 1, 85), view(sage, -1, 80), view(vector, 0, 0, trigger = false, geometry = null))
        val status = DayCouncil.assessments(views, 1).associate { it.botId to it.status }
        assertEquals("QUALIFIED", status[atlas.botId])
        assertEquals("REJECTED", status[sage.botId])
        assertEquals("WAITING", status[vector.botId])
    }
}
