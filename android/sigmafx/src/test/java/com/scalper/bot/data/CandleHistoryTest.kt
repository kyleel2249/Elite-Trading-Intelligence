package com.scalper.bot.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandleHistoryTest {
    private val bar = 900_000L
    private val now = 5_000L * bar + 1L

    private fun candle(i: Long) = Kline(i * bar, 1.0, 1.1, 0.9, 1.0, 5.0)

    /** An exchange holding bars [first, 5000]; bar 5000 is still forming. Newest page 1000, older pages 200. */
    private fun exchange(first: Long = 1L, calls: MutableList<Long?> = ArrayList()) = CandlePageSource { end ->
        calls.add(end)
        val last = if (end == null) 5_000L else end / bar - 1
        val size = if (end == null) 1_000 else 200
        (maxOf(first, last - size + 1)..last).map { candle(it) }
    }

    private fun assertUnbroken(bars: List<Kline>) =
        assertTrue(bars.zipWithNext().all { (a, b) -> b.t - a.t == bar })

    @Test fun pagesBackwardUntilTheTargetWithoutTheFormingBar() = runTest {
        val r = CandleHistory.collect(3_000, bar, now, emptyList(), exchange())
        assertTrue(r.fresh)
        assertEquals(3_000, r.bars.size)
        assertEquals(4_999L * bar, r.bars.last().t)
        assertUnbroken(r.bars)
    }

    @Test fun stopsWhenTheVenueHasNothingOlder() = runTest {
        val r = CandleHistory.collect(6_000, bar, now, emptyList(), exchange(first = 3_501L))
        assertEquals(1_499, r.bars.size)
        assertTrue(r.requests < 8)
    }

    @Test fun savedBarsAreReusedAndOnlyTheNewOnesRequested() = runTest {
        val saved = (2_000L..4_500L).map { candle(it) }
        val r = CandleHistory.collect(3_000, bar, now, saved, exchange())
        assertEquals(1, r.requests)
        assertEquals(3_000, r.bars.size)
        assertUnbroken(r.bars)
    }

    @Test fun anOldSavedCopyIsBridgedWithoutAHole() = runTest {
        val saved = (1_000L..3_000L).map { candle(it) }
        val r = CandleHistory.collect(3_500, bar, now, saved, exchange())
        assertEquals(3_500, r.bars.size)
        assertUnbroken(r.bars)
    }

    @Test fun anUnreachableVenueIsNotReportedAsFresh() = runTest {
        val saved = (1L..10L).map { candle(it) }
        val r = CandleHistory.collect(100, bar, now, saved, { _ -> throw IllegalStateException("offline") })
        assertFalse(r.fresh)
        assertEquals(10, r.bars.size)
    }

    @Test fun theSavedFileReadsBack() = runTest {
        val dir = java.nio.file.Files.createTempDirectory("candles").toFile()
        try {
            CandleHistory.init(dir)
            val first = CandleHistory.load("perp_X_15m", 1_500, bar, now, exchange())
            val calls = ArrayList<Long?>()
            val second = CandleHistory.load("perp_X_15m", 1_500, bar, now, exchange(calls = calls))
            assertEquals(first.bars, second.bars)
            assertEquals(listOf<Long?>(null), calls)
        } finally { dir.deleteRecursively() }
    }
}
