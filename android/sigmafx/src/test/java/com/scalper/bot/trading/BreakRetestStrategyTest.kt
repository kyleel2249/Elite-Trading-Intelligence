package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class BreakRetestStrategyTest {
    private class Bar(val o: Double, val h: Double, val l: Double, val c: Double, val v: Double = 100.0)

    private val barMs = 900_000L
    private val base = 1_700_000_000_000L / 3_600_000L * 3_600_000L

    private fun series(bars: List<Bar>): Series = Series(
        LongArray(bars.size) { base + it * barMs }, DoubleArray(bars.size) { bars[it].o }, DoubleArray(bars.size) { bars[it].h },
        DoubleArray(bars.size) { bars[it].l }, DoubleArray(bars.size) { bars[it].c }, DoubleArray(bars.size) { bars[it].v }
    )

    private fun mirror(bars: List<Bar>): List<Bar> = bars.map { Bar(300.0 - it.o, 300.0 - it.l, 300.0 - it.h, 300.0 - it.c, it.v) }

    private class Scenario(val bars: ArrayList<Bar> = ArrayList(), var price: Double = 100.0) {
        fun step(change: Double, v: Double = 100.0, pad: Double = 0.1) {
            val o = price
            val c = price + change
            bars += Bar(o, maxOf(o, c) + pad, minOf(o, c) - pad, c, v)
            price = c
        }
        fun raw(o: Double, h: Double, l: Double, c: Double, v: Double = 100.0) { bars += Bar(o, h, l, c, v); price = c }
    }

    /**
     * Long break-and-retest on 15m candles: trend, impulse leg, 12-bar consolidation (resistance = level), a breakout close,
     * continuation, a pullback and a final bullish rejection candle at the broken zone.
     */
    private fun longSetup(
        trendStep: Double = 0.1,
        wickOnlyBreak: Boolean = false,
        retestLow: Double = -0.1,
        closeBackInside: Boolean = false
    ): Pair<List<Bar>, Double> {
        val sc = Scenario(price = 100.0)
        repeat(380) { sc.step(trendStep) }
        repeat(12) { sc.step(0.25) }
        val z0 = sc.price
        repeat(12) { j -> sc.step(if (j % 2 == 0) 0.8 else -0.8) }
        val level = sc.bars.takeLast(12).maxOf { it.h }
        val zStart = sc.price
        if (wickOnlyBreak) {
            sc.raw(zStart, level + 0.6, zStart - 0.05, level - 0.1, 400.0)
            sc.raw(level - 0.1, level + 0.0, level - 0.4, level - 0.3)
            sc.raw(level - 0.3, level - 0.1, level - 0.5, level - 0.2)
        } else {
            sc.raw(zStart, level + 0.6, zStart - 0.05, level + 0.5, 400.0)
            sc.raw(level + 0.5, level + 1.0, level + 0.4, level + 0.9)
            sc.raw(level + 0.9, level + 1.3, level + 0.8, level + 1.2)
            sc.raw(level + 1.2, level + 1.25, level + 0.5, level + (if (closeBackInside) -0.2 else 0.7))
        }
        sc.raw(level + 0.35, level + 0.85, level + retestLow, level + 0.8)
        return sc.bars to level
    }

    @Test
    fun longBreakAndRetestSignalsWithStructuralStopAndTwoR() {
        val (bars, _) = longSetup()
        val s = series(bars)
        val d = BreakRetestStrategy.evaluate(s)
        val sig = d.signal
        assertNotNull(d.note, sig)
        sig!!
        assertEquals(1, sig.direction)
        assertEquals(TradingDept.DAY, sig.dept)
        assertEquals(s.t[s.size - 1], sig.barT)
        assertTrue("break_retest" in sig.tags && "htf_bias" in sig.tags && "close_breakout" in sig.tags && "rejection_candle" in sig.tags)
        assertTrue(sig.slPercent >= BreakRetestStrategy.MIN_SL && sig.slPercent <= BreakRetestStrategy.MAX_SL)
        assertEquals(BreakRetestStrategy.RR, sig.tpPercent / sig.slPercent, 1e-9)
        assertTrue(sig.score in BreakRetestStrategy.SCORE_BASE..95)
    }

    @Test
    fun shortBreakAndRetestIsTheMirrorImage() {
        val (bars, _) = longSetup(trendStep = 0.1)
        val d = BreakRetestStrategy.evaluate(series(mirror(bars)))
        val sig = d.signal
        assertNotNull(d.note, sig)
        assertEquals(-1, sig!!.direction)
        assertEquals("SHORT", sig.side)
        assertTrue("break_retest" in sig.tags)
    }

    @Test
    fun aWickBeyondTheZoneWithoutACloseIsNotABreakout() {
        val (bars, _) = longSetup(wickOnlyBreak = true)
        assertNull(BreakRetestStrategy.evaluate(series(bars)).signal)
    }

    @Test
    fun deepReturnIntoTheOriginalRangeIsRejected() {
        val (bars, _) = longSetup(retestLow = -0.8)
        val d = BreakRetestStrategy.evaluate(series(bars))
        assertNull(d.note, d.signal)
    }

    @Test
    fun aCloseBackInsideTheRangeMeansTheBreakoutFailed() {
        val (bars, _) = longSetup(closeBackInside = true)
        val d = BreakRetestStrategy.evaluate(series(bars))
        assertNull(d.note, d.signal)
    }

    @Test
    fun longSetupAgainstTheOneHourTrendIsRejected() {
        val (bars, _) = longSetup(trendStep = -0.08)
        val d = BreakRetestStrategy.evaluate(series(bars))
        assertNull(d.note, d.signal)
    }

    @Test
    fun noEntryWhilePriceIsStillAwayFromTheZone() {
        val (bars, level) = longSetup()
        // The pullback never happens: price keeps running above the zone, so there is no retest to trade.
        val away = bars.dropLast(2) + Bar(level + 1.2, level + 1.6, level + 1.0, level + 1.5) +
            Bar(level + 1.5, level + 1.7, level + 1.45, level + 1.65)
        val d = BreakRetestStrategy.evaluate(series(away))
        assertNull(d.note, d.signal)
    }

    @Test
    fun needsEnoughHistoryAndHonoursPause() {
        val short = series(longSetup().first.takeLast(100))
        assertNull(BreakRetestStrategy.evaluate(short).signal)
        val full = series(longSetup().first)
        val paused = BreakRetestStrategy.evaluate(full, setOf("break_retest"))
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
            val sig = BreakRetestStrategy.evaluate(series(bars)).signal ?: continue
            assertTrue(sig.slPercent in BreakRetestStrategy.MIN_SL..BreakRetestStrategy.MAX_SL)
            assertEquals(BreakRetestStrategy.RR, sig.tpPercent / sig.slPercent, 1e-9)
        }
    }

    @Test
    fun daySquadHandsTheSetupToVectorAndKeepsFiveBotAssessments() {
        val (bars, _) = longSetup()
        val d = DayTradingSquad.evaluate(series(bars))
        val sig = d.signal
        assertNotNull(d.note, sig)
        assertTrue("break_retest" in sig!!.tags)
        assertEquals("day_vector", sig.botId)
        assertEquals(5, d.botAssessments.size)
        assertEquals("QUALIFIED", d.botAssessments.first { it.botId == "day_vector" }.status)
    }
}
