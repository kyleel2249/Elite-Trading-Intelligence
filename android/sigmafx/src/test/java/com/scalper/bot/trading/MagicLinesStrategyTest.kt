package com.scalper.bot.trading

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class MagicLinesStrategyTest {
    private class Bar(val o: Double, val h: Double, val l: Double, val c: Double, val v: Double = 100.0)

    private val barMs = 900_000L
    private val base = 1_700_000_000_000L / 3_600_000L * 3_600_000L

    private fun series(bars: List<Bar>): Series = Series(
        LongArray(bars.size) { base + it * barMs }, DoubleArray(bars.size) { bars[it].o }, DoubleArray(bars.size) { bars[it].h },
        DoubleArray(bars.size) { bars[it].l }, DoubleArray(bars.size) { bars[it].c }, DoubleArray(bars.size) { bars[it].v }
    )

    private fun mirror(bars: List<Bar>): List<Bar> = bars.map { Bar(300.0 - it.o, 300.0 - it.l, 300.0 - it.h, 300.0 - it.c, it.v) }

    /**
     * 1h swing structure (older high 112 and low 98, latest high 110 and low 100), then price falls back to the lower line,
     * pokes it, prints a first green candle that closes 0.35 above the line (well inside the 1.5 ATR limit, so the test does
     * not depend on the exact ATR smoothing) and a next candle that closes above that candle's high.
     * Lines: upper 110 / 112, lower 100 / 98.
     */
    private fun setup(trigger: Boolean = true): List<Bar> {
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
        bars += if (trigger) Bar(100.3, 100.9, 100.25, 100.85) else Bar(100.3, 100.48, 100.25, 100.4)
        return bars
    }

    @Test
    fun buildsTheFourOneHourLines() {
        val s = series(setup())
        val a = Indicators.atr(s.h, s.l, s.c, MagicLinesStrategy.ATR_PERIOD)[s.size - 1]
        val ln = MagicLinesStrategy.lines(s, a)
        assertNotNull(ln)
        ln!!
        assertEquals(110.05, ln.upper1, 0.3)
        assertEquals(112.05, ln.upper2!!, 0.3)
        assertEquals(99.95, ln.lower1, 0.3)
        assertEquals(97.95, ln.lower2!!, 0.3)
    }

    @Test
    fun buySignalAtTheLowerLinesWithStopUnderTheCandleAndTargetAtTheUpperLine() {
        val s = series(setup())
        val d = MagicLinesStrategy.evaluate(s)
        val sig = d.signal
        assertNotNull(d.note, sig)
        sig!!
        assertEquals(1, sig.direction)
        assertEquals(TradingDept.DAY, sig.dept)
        assertEquals(s.t[s.size - 1], sig.barT)
        assertTrue(MagicLinesStrategy.TAG in sig.tags && "line_touch" in sig.tags && "confirmation_candle" in sig.tags)
        assertTrue(sig.slPercent in MagicLinesStrategy.MIN_SL..MagicLinesStrategy.MAX_SL)
        assertTrue(sig.tpPercent / sig.slPercent in MagicLinesStrategy.MIN_RR..(MagicLinesStrategy.MAX_RR + 1e-9))
        assertTrue(sig.score in MagicLinesStrategy.SCORE_BASE..95)
    }

    @Test
    fun sellSignalAtTheUpperLinesIsTheMirrorImage() {
        val d = MagicLinesStrategy.evaluate(series(mirror(setup())))
        val sig = d.signal
        assertNotNull(d.note, sig)
        assertEquals(-1, sig!!.direction)
        assertEquals("SHORT", sig.side)
        assertTrue(MagicLinesStrategy.TAG in sig.tags)
    }

    @Test
    fun noEntryUntilTheNextCandleCloseBeyondTheFirstCandle() {
        val d = MagicLinesStrategy.evaluate(series(setup(trigger = false)))
        assertNull(d.note, d.signal)
    }

    @Test
    fun aRedCandleAtTheLineIsNotAConfirmation() {
        val bars = setup().toMutableList()
        bars[bars.size - 2] = Bar(100.2, 100.3, 99.9, 99.95)
        val d = MagicLinesStrategy.evaluate(series(bars))
        assertNull(d.note, d.signal)
    }

    @Test
    fun needsEnoughHistoryAndHonoursPause() {
        assertNull(MagicLinesStrategy.evaluate(series(setup().takeLast(100))).signal)
        val paused = MagicLinesStrategy.evaluate(series(setup()), setOf(MagicLinesStrategy.TAG))
        assertNull(paused.signal)
        assertTrue(paused.note.contains("paused"))
    }

    @Test
    fun randomWalksNeverBreakStopOrRewardRules() {
        for (seed in 1L..200L) {
            val r = Random(seed)
            var price = 100.0
            val bars = ArrayList<Bar>()
            repeat(600) {
                val o = price
                price *= 1.0 + (r.nextDouble() - 0.5) * 0.0008 + r.nextGaussian() * 0.003
                bars += Bar(o, maxOf(o, price) * (1 + Math.abs(r.nextGaussian()) * 0.002), minOf(o, price) * (1 - Math.abs(r.nextGaussian()) * 0.002), price, 100.0 + Math.abs(r.nextGaussian()) * 200.0)
            }
            val sig = MagicLinesStrategy.evaluate(series(bars)).signal ?: continue
            assertTrue(sig.slPercent in MagicLinesStrategy.MIN_SL..MagicLinesStrategy.MAX_SL)
            assertTrue(sig.tpPercent / sig.slPercent in (MagicLinesStrategy.MIN_RR - 1e-9)..(MagicLinesStrategy.MAX_RR + 1e-9))
            assertTrue(sig.direction == 1 || sig.direction == -1)
        }
    }

    @Test
    fun daySquadHandsTheSetupToVegaAndKeepsFiveBotAssessments() {
        val d = DayTradingSquad.evaluate(series(setup()))
        val sig = d.signal
        assertNotNull(d.note, sig)
        assertTrue(MagicLinesStrategy.TAG in sig!!.tags)
        assertEquals("day_vega", sig.botId)
        assertEquals(5, d.botAssessments.size)
        assertEquals("QUALIFIED", d.botAssessments.first { it.botId == "day_vega" }.status)
    }
}
