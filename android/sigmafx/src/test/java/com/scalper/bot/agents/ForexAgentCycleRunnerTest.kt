package com.scalper.bot.agents

import com.scalper.bot.data.Kline
import org.junit.Assert.assertEquals
import org.junit.Test

class ForexAgentCycleRunnerTest {
    @Test
    fun onlyFullyClosedCandlesArePassedToTheForexStrategy() {
        val bars = listOf(
            Kline(10_000L, 1.0, 1.1, 0.9, 1.05, 10.0),
            Kline(95_000L, 1.0, 1.1, 0.9, 1.05, 10.0),
            Kline(100_000L, 1.0, 1.1, 0.9, 1.05, 10.0)
        )

        val closed = ForexAgentCycleRunner.closedKlines(bars, intervalMs = 5_000L, nowMs = 100_000L)

        assertEquals(listOf(10_000L, 95_000L), closed.map { it.t })
    }
}
