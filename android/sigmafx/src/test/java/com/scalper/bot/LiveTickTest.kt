package com.scalper.bot

import com.scalper.bot.data.Kline
import com.scalper.bot.data.LiveTick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LiveTickTest {
    private fun k(t: Long, o: Double, h: Double, l: Double, c: Double) = Kline(t, o, h, l, c, 1.0)

    private val series = listOf(k(1, 100.0, 101.0, 99.0, 100.5), k(2, 100.5, 102.0, 100.0, 101.0))

    @Test fun closeFollowsQuoteAndHighExtends() {
        val out = LiveTick.merge(series, 103.0)
        assertEquals(2, out.size)
        assertEquals(103.0, out.last().c, 0.0)
        assertEquals(103.0, out.last().h, 0.0)
        assertEquals(100.0, out.last().l, 0.0)
    }

    @Test fun lowExtendsWhenQuoteBreaksIt() {
        val out = LiveTick.merge(series, 99.5)
        assertEquals(99.5, out.last().c, 0.0)
        assertEquals(99.5, out.last().l, 0.0)
        assertEquals(102.0, out.last().h, 0.0)
    }

    @Test fun earlierCandlesAreUntouched() {
        val out = LiveTick.merge(series, 103.0)
        assertEquals(series.first(), out.first())
    }

    @Test fun invalidOrDeviantQuotesAreIgnored() {
        assertSame(series, LiveTick.merge(series, null))
        assertSame(series, LiveTick.merge(series, 0.0))
        assertSame(series, LiveTick.merge(series, Double.NaN))
        assertSame(series, LiveTick.merge(series, 500.0))
        assertSame(emptyList<Kline>(), LiveTick.merge(emptyList(), 100.0).let { if (it.isEmpty()) emptyList() else it })
    }

    @Test fun unchangedQuoteReturnsSameList() {
        assertSame(series, LiveTick.merge(series, 101.0))
    }

    @Test fun statusReflectsDataAge() {
        assertEquals("OFFLINE", LiveTick.statusAfterMiss(false, 0L, 50_000L))
        assertEquals("LIVE", LiveTick.statusAfterMiss(true, 45_000L, 50_000L))
        assertEquals("STALE", LiveTick.statusAfterMiss(true, 30_000L, 50_000L))
    }
}
