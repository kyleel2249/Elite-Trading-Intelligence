package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForexDayTradingCouncilTest {
    private fun series(count: Int, intervalMs: Long): Series {
        val t = LongArray(count) { it * intervalMs }
        val c = DoubleArray(count) { 1.25 + it * 0.00001 }
        val o = DoubleArray(count) { c[it] - 0.000005 }
        val h = DoubleArray(count) { c[it] + 0.00002 }
        val l = DoubleArray(count) { c[it] - 0.00002 }
        val v = DoubleArray(count) { 100.0 }
        return Series(t, o, h, l, c, v)
    }

    @Test fun everyExistingDayBotSubmitsAnIndependentForexAssessment() {
        val decision = DayTradingSquad.evaluateForex("GBPUSD", series(240, 3_600_000L), series(120, 300_000L))
        assertEquals(
            setOf("day_atlas", "day_vega", "day_vector", "day_lyra", "day_sage"),
            decision.botAssessments.map { it.botId }.toSet()
        )
        assertEquals(5, decision.botAssessments.size)
    }

    @Test fun forexCouncilRejectsCryptoAndGoldSymbols() {
        val decision = DayTradingSquad.evaluateForex("XAUTUSDT", series(240, 3_600_000L), series(120, 300_000L))
        assertNull(decision.signal)
        assertTrue(decision.note.contains("only the GBPUSDUSDT perpetual"))
    }
}
