package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DayStyleTest {
    @Test fun coversEveryScalperAndAgentOnce() {
        val ids = DayStyle.bots.map { it.first }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("bot_vega" in ids && "agent_atlas" in ids)
    }

    @Test fun ownIdsHoldForADayAndStayOutOfDepartmentRecords() {
        val id = DayStyle.PREFIX + "bot_vega"
        assertEquals(TradingDept.DAY.maxHoldMs, TakeProfitLadder.maxHoldMs(id))
        assertNull(DeptTradeCodec.parseStrategyId(id))
    }

    @Test fun nothingRunsWhenNoBotIsOnAndShortHistoryIsExplained() {
        val empty = Series.from(emptyList())
        assertTrue(DayStyle.evaluate(empty, emptySet()).isEmpty())
        val check = DayStyle.evaluate(empty, setOf("bot_vega")).single()
        assertNull(check.signal)
        assertTrue(check.reason.contains("15m candles"))
    }

    @Test fun statsReportNetWinLossAndDrawdown() {
        val s = DayStyleStats.of(listOf(2.0, -1.0, -1.0, 3.0))
        assertEquals(4, s.trades)
        assertEquals(2, s.wins)
        assertEquals(3.0, s.netPct, 1e-9)
        assertEquals(2.5, s.avgWinPct, 1e-9)
        assertEquals(-1.0, s.avgLossPct, 1e-9)
        assertEquals(2.0, s.maxDrawdownPct, 1e-9)
    }
}
