package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SessionCycleStrategyTest {
    private class Bar(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double = 100.0)

    private val barMs = 900_000L
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun series(bars: List<Bar>) = Series(
        LongArray(bars.size) { bars[it].t }, DoubleArray(bars.size) { bars[it].o }, DoubleArray(bars.size) { bars[it].h },
        DoubleArray(bars.size) { bars[it].l }, DoubleArray(bars.size) { bars[it].c }, DoubleArray(bars.size) { bars[it].v }
    )

    private fun mirror(bars: List<Bar>) = bars.map { Bar(it.t, 300.0 - it.o, 300.0 - it.l, 300.0 - it.h, 300.0 - it.c, it.v) }

    /**
     * Winter New York day 2026-01-14 (EST): Asia = 00:00–06:00 UTC, London = 08:00–13:00 UTC, New York opens 13:00 UTC.
     * History from 2026-01-10 so the Day squad (400 bars) can run. [london] maps a London bar index (0..19) to its close.
     */
    private fun day(asiaTop: Double, london: (Int) -> Double): MutableList<Bar> {
        val bars = ArrayList<Bar>()
        var price = 99.2
        fun bar(t: Long, close: Double) {
            bars += Bar(t, price, maxOf(price, close) + 0.05, minOf(price, close) - 0.05, close)
            price = close
        }
        var t = ms("2026-01-10T00:00:00Z")
        val asiaStart = ms("2026-01-14T00:00:00Z")
        val asiaEnd = ms("2026-01-14T06:00:00Z")
        val londonStart = ms("2026-01-14T08:00:00Z")
        val nyOpen = ms("2026-01-14T13:00:00Z")
        var k = 0
        while (t < nyOpen) {
            val close = when {
                t < asiaStart -> 99.2 + (if ((k / 4) % 2 == 0) 0.3 else -0.3) * ((k % 4) / 4.0)
                t < asiaEnd -> { val phase = ((t - asiaStart) / barMs).toInt() % 8; if (phase < 4) 98.2 + (asiaTop - 98.2) * phase / 4.0 else asiaTop - (asiaTop - 98.2) * (phase - 4) / 4.0 }
                t < londonStart -> 99.5
                else -> london(((t - londonStart) / barMs).toInt())
            }
            bar(t, close)
            t += barMs; k++
        }
        return bars
    }

    private fun at(iso: String) = ms("2026-01-14T${iso}:00Z")

    /** A: London rallies through the Asia high and closes above it; New York tops and displaces back below it. */
    private fun scenarioA(): List<Bar> {
        val bars = day(100.3) { i -> 99.5 + (100.8 - 99.5) * (i + 1) / 20.0 }
        bars += Bar(at("13:00"), 100.8, 100.9, 100.75, 100.85)
        bars += Bar(at("13:15"), 100.85, 100.88, 100.78, 100.82)
        bars += Bar(at("13:30"), 100.82, 100.86, 100.2, 100.25, 180.0)
        return bars
    }

    @Test fun scenarioALondonExpandedNewYorkDistributesTheOppositeWay() {
        val bars = scenarioA()
        val d = SessionCycleStrategy.day(series(bars))!!
        assertEquals(100.35, d.asiaHigh, 1e-9)
        assertEquals(98.15, d.asiaLow, 1e-9)
        assertTrue(d.londonTookHigh)

        val waiting = SessionCycleStrategy.evaluate(series(bars.dropLast(1)))
        assertNull(waiting.signal)
        assertTrue(waiting.note, waiting.note.startsWith("A:"))

        val decision = SessionCycleStrategy.evaluate(series(bars))
        val sig = decision.signal
        assertNotNull(decision.note, sig)
        sig!!
        assertEquals(-1, sig.direction)
        assertTrue("scenario_london_expanded" in sig.tags)
        assertTrue("volume_confirmed" in sig.tags)
        // Stop beyond New York's high (100.9) plus a small ATR buffer; target the Asia low.
        assertTrue(sig.slPercent in 0.6..0.9)
        assertTrue(sig.tpPercent / sig.slPercent >= SessionCycleStrategy.MIN_RR)
        assertEquals((100.25 - 98.15) / 100.25 * 100.0, sig.tpPercent, 1e-6)
    }

    @Test fun onlyTheFirstNewYorkConfirmationOfTheDayIsASignal() {
        val bars = scenarioA().toMutableList()
        bars += Bar(at("13:45"), 100.25, 100.3, 99.9, 99.95)
        val decision = SessionCycleStrategy.evaluate(series(bars))
        assertNull(decision.signal)
        assertEquals("today's New York confirmation already happened", decision.note)
    }

    @Test fun mirroredLondonSweepOfTheAsiaLowGivesALong() {
        val sig = SessionCycleStrategy.evaluate(series(mirror(scenarioA()))).signal
        assertNotNull(sig)
        assertEquals(1, sig!!.direction)
    }

    /** C: London takes the Asia high and turns back below it before New York; New York continues lower. */
    @Test fun scenarioCLondonAlreadyDistributingNewYorkContinues() {
        val bars = day(100.3) { i -> if (i < 10) 99.5 + (100.6 - 99.5) * (i + 1) / 10.0 else 100.6 - (100.6 - 100.0) * (i - 9) / 10.0 }
        bars += Bar(at("13:00"), 100.0, 100.15, 99.95, 100.1)
        bars += Bar(at("13:15"), 100.1, 100.2, 100.0, 100.05)
        bars += Bar(at("13:30"), 100.05, 100.08, 99.5, 99.55)
        val d = SessionCycleStrategy.day(series(bars))!!
        assertTrue(d.londonTookHigh && d.londonClose < d.asiaHigh)
        val sig = SessionCycleStrategy.evaluate(series(bars)).signal
        assertNotNull(sig)
        assertEquals(-1, sig!!.direction)
        assertTrue("scenario_london_distributing" in sig.tags)
    }

    /** B: London stays inside Asia; New York sweeps the Asia low, then displaces up. */
    @Test fun scenarioBNewYorkSweepsTheAsiaLevelAndReverses() {
        val bars = day(100.8) { 99.3 }
        bars += Bar(at("13:00"), 99.3, 99.32, 98.25, 98.3)
        bars += Bar(at("13:15"), 98.3, 98.35, 98.0, 98.1)
        bars += Bar(at("13:30"), 98.1, 98.25, 98.05, 98.2)
        bars += Bar(at("13:45"), 98.2, 98.3, 98.1, 98.15)
        val waiting = SessionCycleStrategy.evaluate(series(bars))
        assertNull(waiting.signal)
        assertTrue(waiting.note, waiting.note.startsWith("B:"))
        bars += Bar(at("14:00"), 98.15, 98.85, 98.1, 98.8)
        val sig = SessionCycleStrategy.evaluate(series(bars)).signal
        assertNotNull(sig)
        assertEquals(1, sig!!.direction)
        assertTrue("scenario_london_inside" in sig.tags && "ny_sweep" in sig.tags)
    }

    @Test fun londonInsideWithoutANewYorkSweepHasNoBias() {
        val bars = day(100.8) { 99.3 }
        bars += Bar(at("13:00"), 99.3, 99.4, 99.2, 99.35)
        assertNull(SessionCycleStrategy.evaluate(series(bars)).signal)
    }

    @Test fun noSignalOutsideTheNewYorkWindow() {
        val bars = scenarioA().dropLast(3).toMutableList()
        // The same displacement candle at 17:00 UTC (12:00 New York) is after the entry window.
        var t = at("13:00")
        while (t < at("17:00")) { bars += Bar(t, 100.8, 100.85, 100.75, 100.8); t += barMs }
        bars += Bar(at("17:00"), 100.82, 100.86, 100.2, 100.25)
        val decision = SessionCycleStrategy.evaluate(series(bars))
        assertNull(decision.signal)
        assertTrue(decision.note.startsWith("outside the New York window"))
    }

    @Test fun sessionWindowsFollowDaylightSaving() {
        // Summer (EDT / BST): New York opens at 12:00 UTC.
        val t = ms("2026-07-15T12:00:00Z")
        val bars = (0 until 200).map { i -> val c = 100.0 + (i % 7) * 0.1; Bar(t - (199 - i) * barMs, c, c + 0.2, c - 0.2, c) }
        val d = SessionCycleStrategy.day(series(bars))!!
        assertEquals(ms("2026-07-15T12:00:00Z"), d.nyOpenMs)
        assertEquals(ms("2026-07-15T15:30:00Z"), d.nyEndMs)
    }

    @Test fun pausedAndShortHistoryFailClosed() {
        assertNull(SessionCycleStrategy.evaluate(series(scenarioA()), setOf(SessionCycleStrategy.TAG)).signal)
        assertNull(SessionCycleStrategy.evaluate(series(scenarioA().takeLast(50))).signal)
    }

    @Test fun daySquadRoutesTheSetupToLyraUnderHerRiskPolicy() {
        val s = series(scenarioA())
        assertTrue(s.size >= DayTradingStrategy.MIN_BARS)
        val sig = DayTradingSquad.evaluate(s).signal
        assertNotNull(sig)
        assertTrue(SessionCycleStrategy.TAG in sig!!.tags)
        assertEquals("day_lyra", sig.botId)
        assertTrue(sig.slPercent <= DayTradingBotPersona.LYRA.maxStopPct)
    }
}
