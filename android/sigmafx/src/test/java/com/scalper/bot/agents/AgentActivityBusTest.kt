package com.scalper.bot.agents

import com.scalper.bot.risk.OrderIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentActivityBusTest {
    @Before
    fun reset() {
        AgentActivityBus.resetForTest()
    }

    private fun report(decision: CycleDecision, side: String? = null, intent: OrderIntent? = null) = CycleReport(
        listOf(PhaseLog(AgentRole.RESEARCHER, "regime read"), PhaseLog(AgentRole.TRADER, "decision text")),
        null, null, decision, side, intent
    )

    @Test
    fun phasesArePublishedInOrderThenDecision() {
        AgentActivityBus.cycleFinished("BTCUSDT", report(CycleDecision.NO_TRADE))
        val ev = AgentActivityBus.events
        assertEquals(3, ev.size)
        assertEquals(AgentRole.RESEARCHER, ev[0].role)
        assertEquals(AgentRole.TRADER, ev[1].role)
        assertEquals(FloorEventKind.DECISION, ev[2].kind)
        assertEquals(CycleDecision.NO_TRADE, ev[2].decision)
        assertTrue(ev[0].id < ev[1].id && ev[1].id < ev[2].id)
    }

    @Test
    fun strategyTpSlOverrideLevelsWhenPositionFollowsTradeDecision() {
        val intent = OrderIntent(
            symbol = "BTCUSDT", broker = "Bitget", side = "LONG", capitalUsd = 10.0,
            leverage = 10, tpPercent = 1.0, slPercent = 0.5
        )
        AgentActivityBus.cycleFinished("BTCUSDT", report(CycleDecision.TRADE, "LONG", intent))
        AgentActivityBus.positionOpened("p1", "BTCUSDT", "Bitget", "LONG", 100.0, 100.45, 99.8, 10.0, 10)
        val p = AgentActivityBus.openPosition
        assertNotNull(p)
        assertEquals(101.0, p!!.tp, 1e-9)
        assertEquals(99.5, p.sl, 1e-9)
    }

    @Test
    fun suppliedLevelsAreKeptWithoutAMatchingTradeDecision() {
        AgentActivityBus.positionOpened("p1", "BTCUSDT", "Bitget", "SHORT", 100.0, 99.55, 100.2, 10.0, 10)
        val p = AgentActivityBus.openPosition
        assertNotNull(p)
        assertEquals(99.55, p!!.tp, 1e-9)
        assertEquals(100.2, p.sl, 1e-9)
    }

    @Test
    fun closingClearsThePositionAndRecordsPnl() {
        AgentActivityBus.positionOpened("p1", "ETHUSDT", "Bitget", "LONG", 3000.0, 3010.0, 2995.0, 5.0, 10)
        AgentActivityBus.positionClosed("ETHUSDT", "LONG", 0.1234, 0.25, "TP HIT", "FORWARD")
        assertNull(AgentActivityBus.openPosition)
        val last = AgentActivityBus.events.last()
        assertEquals(FloorEventKind.POSITION_CLOSED, last.kind)
        assertEquals(0.1234, last.pnlUsd!!, 1e-9)
    }

    @Test
    fun operationalActionsArePublishedToTheVisualFeed() {
        AgentActivityBus.operation("BTCUSDT", "RISK VETO", "Daily loss limit reached; no order sent.", "LONG", CycleDecision.BLOCKED)
        val event = AgentActivityBus.events.single()
        assertEquals(FloorEventKind.OPERATION, event.kind)
        assertEquals("BTCUSDT", event.symbol)
        assertTrue(event.text.contains("RISK VETO"))
        assertEquals(CycleDecision.BLOCKED, event.decision)
    }

    @Test
    fun operationEventsAreForwardedToPersistentArchiveSink() {
        val captured = mutableListOf<FloorEventKind>()
        AgentActivityBus.sink = { captured += it.kind }
        try {
            AgentActivityBus.operation("ETHUSDT", "LIVE ORDER ACCEPTED", "Day squad order accepted.")
            assertEquals(listOf(FloorEventKind.OPERATION), captured)
        } finally {
            AgentActivityBus.sink = null
        }
    }

    @Test
    fun feedIsCappedAndIdsKeepIncreasing() {
        repeat(250) { AgentActivityBus.cycleSkipped("BTCUSDT", "skip $it") }
        val ev = AgentActivityBus.events
        assertTrue(ev.size <= 200)
        assertEquals(250L, ev.last().id)
    }
}
