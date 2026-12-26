package com.scalper.bot.lab

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class LabSetupsTest {
    private class Bar(val o: Double, val h: Double, val l: Double, val c: Double)

    private val barMs = 900_000L
    private val base = 1_700_000_000_000L / 3_600_000L * 3_600_000L

    private fun series(bars: List<Bar>): Series = Series(
        LongArray(bars.size) { base + it * barMs }, DoubleArray(bars.size) { bars[it].o }, DoubleArray(bars.size) { bars[it].h },
        DoubleArray(bars.size) { bars[it].l }, DoubleArray(bars.size) { bars[it].c }, DoubleArray(bars.size) { 100.0 }
    )

    /**
     * The Magic Lines buy scenario (1h lines 110 / 112 above and 100 / 98 below, a first green candle at the lower line and
     * an entry candle closing above it), followed by a steady climb so the trade has bars to play out. The setup's last
     * candle is index [SETUP_BARS] - 1; the trade then opens at the next open.
     */
    private fun scenario(): List<Bar> {
        val bars = ArrayList<Bar>()
        var price = 104.0
        fun go(target: Double, count: Int) {
            val step = (target - price) / count
            repeat(count) {
                val o = price
                val c = price + step
                bars += Bar(o, maxOf(o, c) + 0.05, minOf(o, c) - 0.05, c)
                price = c
            }
        }
        listOf(106.0, 104.0, 106.0, 104.0, 98.0, 112.0, 100.0, 110.0).forEachIndexed { k, p -> go(p, if (k > 3) 48 else 24) }
        go(100.15, 40)
        bars += Bar(100.15, 100.2, 99.95, 100.05)
        bars += Bar(100.1, 100.5, 99.95, 100.3)
        bars += Bar(100.3, 100.9, 100.25, 100.85)
        check(bars.size == SETUP_BARS)
        price = 100.85
        go(112.0, 100)
        return bars
    }

    @Test
    fun magicLinesReplaysIntoATradeOpenedOnTheNextBar() {
        val s = series(scenario())
        val trades = LabSetups.trades(s, LabSetup.MAGIC_LINES)
        assertTrue("expected at least one trade", trades.isNotEmpty())
        val first = trades.firstOrNull { it.entryMs == s.t[SETUP_BARS] }
        assertNotNull("the buy signal on the last setup candle must open a trade at the next open", first)
        assertEquals(1, first!!.side)
        assertTrue(trades.all { it.netPct.isFinite() && (it.side == 1 || it.side == -1) && it.exitMs >= it.entryMs })
    }

    @Test
    fun shortHistoryGivesNoTradesAndIdsRoundTrip() {
        val short = series(scenario().take(120))
        LabSetup.values().forEach { assertTrue(LabSetups.trades(short, it).isEmpty()) }
        assertEquals(LabSetup.values().size, LabSetup.values().map { it.id }.toSet().size)
        LabSetup.values().forEach { assertEquals(it, LabSetup.byId(it.id)) }
        assertNull(LabSetup.byId("setup:unknown"))
        assertTrue(LabSetup.values().all { it.id.startsWith("setup:") })
    }

    @Test
    fun randomWalksNeverProduceBrokenTrades() {
        for (seed in 1L..3L) {
            val r = Random(seed)
            var price = 100.0
            val bars = ArrayList<Bar>()
            repeat(500) {
                val o = price
                price *= 1.0 + (r.nextDouble() - 0.5) * 0.0008 + r.nextGaussian() * 0.003
                bars += Bar(o, maxOf(o, price) * (1 + Math.abs(r.nextGaussian()) * 0.002), minOf(o, price) * (1 - Math.abs(r.nextGaussian()) * 0.002), price)
            }
            val s = series(bars)
            for (setup in LabSetup.values()) {
                val trades = LabSetups.trades(s, setup)
                assertTrue(trades.all { it.netPct.isFinite() && (it.side == 1 || it.side == -1) && it.exitMs >= it.entryMs })
                assertEquals(trades.sortedBy { it.entryMs }, trades)
            }
        }
    }

    private companion object {
        /** Candles of the Magic Lines buy scenario up to and including its entry candle. */
        const val SETUP_BARS = 331
    }
}
