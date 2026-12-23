package com.sigmael.bot.domain

import org.junit.Assert.*
import org.junit.Test

class ResearchEnginesTest {
    private fun vote(id: String, direction: TradeDirection, now: Long = 1_000L, veto: Boolean = false) =
        AgentVote(id, "analyst", direction, 0.9, "fixture", now, veto)

    @Test fun councilRequiresDistinctFreshAgents() {
        val result = AgentCouncilEngine.evaluate(listOf(vote("a", TradeDirection.LONG), vote("a", TradeDirection.LONG)), 1_000L)
        assertEquals(CouncilStatus.INSUFFICIENT_VOTES, result.status)
        assertFalse(result.executionEligible)
    }

    @Test fun councilHonoursExplicitRiskVeto() {
        val votes = listOf(vote("a", TradeDirection.LONG), vote("b", TradeDirection.LONG),
            vote("risk", TradeDirection.NEUTRAL, veto = true))
        assertEquals(CouncilStatus.RISK_VETO, AgentCouncilEngine.evaluate(votes, 1_000L).status)
    }

    @Test fun councilBuildsDirectionalConsensus() {
        val votes = listOf(vote("a", TradeDirection.LONG), vote("b", TradeDirection.LONG),
            vote("c", TradeDirection.SHORT))
        val result = AgentCouncilEngine.evaluate(votes, 1_000L)
        assertEquals(CouncilStatus.READY, result.status)
        assertEquals(StrategySignal.LONG, result.direction)
    }

    @Test fun strategyCatalogRejectsInsufficientHistory() {
        val bars = (0..5).map { i -> MarketBar(i.toLong(), 100.0, 101.0, 99.0, 100.0, 1.0) }
        val result = StrategyCatalog.evaluate(ResearchStrategyType.DONCHIAN_BREAKOUT, bars)
        assertEquals(StrategySignal.FLAT, result.signal)
    }

    @Test fun riskAnalyticsCalculatesLossStreakAndExpectancy() {
        fun trade(r: Double) = BacktestTrade(StrategySignal.LONG, 1L, 2L, 100.0, 101.0, r)
        val result = ResearchRiskAnalytics.calculate(listOf(trade(2.0), trade(-1.0), trade(-2.0), trade(1.0)))
        assertEquals(4, result.tradeCount)
        assertEquals(2, result.maxConsecutiveLosses)
        assertEquals(50.0, result.winRatePct, 0.001)
        assertEquals(0.0, result.expectancyPct, 0.001)
    }
}
