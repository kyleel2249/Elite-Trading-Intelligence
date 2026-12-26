package com.scalper.bot.council

import com.scalper.bot.history.EventType
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.trading.DeptTrade
import com.scalper.bot.trading.TradingDept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeCouncilTest {
    private val sol = CouncilSubjects.department(TradingDept.SCALPING, "SOLUSDT")
    private fun trades(count: Int, net: Double, live: Boolean = false, start: Long = 0L) =
        (1..count).map { CouncilTrade(start + it, sol, "SOLUSDT", live, net, "LONDON") }

    private fun sit(trades: List<CouncilTrade>, state: CouncilState = CouncilState(), backtest: List<Double>? = null, to: Long = 1_000L, decisions: List<CouncilDecision> = emptyList()) =
        TradeCouncil.convene(CouncilInput("test", state.reviewedToMs, to, trades, decisions, listOfNotNull(backtest?.let { CouncilBacktest(sol, it) })), state)

    private fun ruling(s: CouncilState) = s.rulings.getValue(sol).ruling

    @Test fun thinEvidenceRestrictsNothing() {
        val (state, _) = sit(trades(3, -1.0))
        assertEquals(Ruling.OBSERVE, ruling(state))
        assertNull(TradeCouncil.liveRefusal(state, sol))
        assertEquals(10.0, TradeCouncil.liveCapital(state, sol, 10.0), 1e-9)
    }

    @Test fun profitableForwardResultsWithBacktestAreApproved() {
        val (state, _) = sit(trades(15, 0.3), backtest = List(12) { 0.2 })
        assertEquals(Ruling.APPROVED, ruling(state))
    }

    @Test fun backtestAloneOnlyCausesProbation() {
        val (state, _) = sit(emptyList(), backtest = List(12) { -0.3 })
        assertEquals(Ruling.PROBATION, ruling(state))
        assertEquals(10.0, TradeCouncil.liveCapital(state, sol, 10.0), 1e-9)
        assertEquals(1.2, TradeCouncil.liveCapital(state, sol, 1.2), 1e-9)
    }

    @Test fun losingForwardAndBacktestBenchTheStrategyAndNewEvidenceEarnsItBack() {
        val losing = trades(15, -0.3)
        val (benched, minutes) = sit(losing, backtest = List(12) { -0.3 })
        assertEquals(Ruling.BENCHED, ruling(benched))
        assertNotNull(TradeCouncil.liveRefusal(benched, sol))
        assertTrue(minutes.lines.any { it.contains("Benched") })
        val (still, _) = sit(losing, benched, to = 2_000L)
        assertEquals(Ruling.BENCHED, ruling(still))
        assertEquals(1_000L, still.rulings.getValue(sol).benchedAtMs)
        assertEquals(2, still.actions.first { it.key == "bench:$sol" }.sessionsOpen)
        val (back, _) = sit(losing + trades(14, 0.4, start = 1_100L), still, to = 3_000L)
        assertEquals(Ruling.PROBATION, ruling(back))
        assertTrue(back.actions.none { it.key == "bench:$sol" })
    }

    @Test fun liveLossStreakDrawsAnObjection() {
        val (state, _) = sit(trades(4, -0.5, live = true))
        assertEquals(Ruling.PROBATION, ruling(state))
    }

    @Test fun everySessionTradeAndRecurringBlockerIsReviewed() {
        val decisions = (1..6).map { CouncilDecision(it.toLong(), "SOLUSDT", DecisionKind.REJECTED, "[RISK BLOCKED] spread $it bps", false) } +
            CouncilDecision(9, "SOLUSDT", DecisionKind.UNRESOLVED, "timeout", true)
        val (state, minutes) = sit(trades(2, 0.1), decisions = decisions)
        assertEquals(2, minutes.lines.count { it.startsWith("LIVE $sol") })
        assertTrue(state.actions.any { it.key.startsWith("blocker:") })
        assertTrue(state.actions.any { it.key == "unresolved" })
        assertEquals(1, state.scores.size)
    }

    @Test fun reviewOnRequestDoesNotMoveTheScheduledBoundary() {
        val (state, _) = TradeCouncil.convene(CouncilInput("now", 0, 500, trades(2, 0.1), emptyList(), emptyList()), CouncilState(reviewedToMs = 100), scheduled = false)
        assertEquals(100L, state.reviewedToMs)
        assertTrue(state.scores.isEmpty())
    }

    @Test fun stateSurvivesARoundTripAndDamageIsIgnored() {
        val (state, _) = sit(trades(15, -0.3), backtest = List(12) { -0.3 })
        assertEquals(state, CouncilCodec.decode(CouncilCodec.encode(state)))
        assertEquals(CouncilState(), CouncilCodec.decode("not json"))
    }

    @Test fun evidenceIsReadFromTheAppsOwnRecords() {
        val t = CouncilEvidence.fromDepartment(DeptTrade(1, TradingDept.SCALPING, "SOLUSDT", true, -0.2, listOf("bos"), "Off-session"))
        assertEquals(sol, t.subject)
        assertEquals(1, t.faults.size)
        assertEquals(sol, CouncilSubjects.of("DEPT:SCALPING:scalping:bos", "SOLUSDT"))
        assertEquals("STRAT:FXBR:EURUSD:EURUSDUSDT", CouncilSubjects.of("FXBR:EURUSD", "EURUSDUSDT"))
        assertNotNull(CouncilEvidence.fromEvent(JournalEvent(1, EventType.ACTIVITY, "SOLUSDT", "[RISK VETO] too wide")))
        assertNull(CouncilEvidence.fromEvent(JournalEvent(1, EventType.ACTIVITY, "SOLUSDT", "[DEPT SCAN] nothing blocked")))
    }

    @Test fun analystsAreScoredOnWhetherTheirStanceWasRight() {
        val t = CouncilTrade(1, sol, "SOLUSDT", false, -1.0, "LONDON", panel = mapOf("Skeptic" to "OPPOSE", "Price" to "SUPPORT", "Macro" to "ABSTAIN"))
        assertEquals(mapOf("Price" to (0 to 1), "Skeptic" to (1 to 1)), TradeCouncil.analystScores(listOf(t)))
    }
}
