package com.scalper.bot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedValidatorTest {
    private val m15 = 900_000L
    private val now = 1_790_000_000_000L
    private fun bars(n: Int, end: Long = now, p: Double = 1.0): List<Kline> {
        val last = end / m15 * m15 - m15
        return List(n) { i -> Kline(last - (n - 1 - i) * m15, p, p * 1.001, p * 0.999, p, 1.0) }
    }
    private fun reason(c: List<Kline>, min: Int = 40) = FeedValidator.validate(c, m15, min, now).reason

    @Test fun aGoodFeedIsAccepted() = assertTrue(FeedValidator.validate(bars(50), m15, 40, now).ok)

    @Test fun everyKindOfBadFeedIsRejectedWithItsOwnReason() {
        val good = bars(50)
        assertEquals("no_candles", reason(emptyList()))
        assertEquals("insufficient_history", reason(good.take(10)))
        assertEquals("stale_feed", reason(bars(50, now - 6 * 3_600_000L)))
        assertEquals("non_numeric_candle", reason(good.toMutableList().also { it[5] = it[5].copy(o = Double.NaN) }))
        assertEquals("non_positive_price", reason(good.toMutableList().also { it[5] = it[5].copy(c = -1.0) }))
        assertEquals("inconsistent_ohlc", reason(good.toMutableList().also { it[5] = it[5].copy(h = it[5].o * 0.5) }))
        assertEquals("unordered_or_duplicate_timestamps", reason(good.toMutableList().also { it[6] = it[5] }))
    }

    @Test fun aFormingBarIsNeverUsedAndAlignmentNeedsTheSameNewestBar() {
        val good = bars(5)
        val forming = good + Kline(now / m15 * m15, 1.0, 1.0, 1.0, 1.0, 0.0)
        assertEquals(good.size, FeedValidator.closed(forming, m15, now).size)
        assertTrue(FeedValidator.newestAligned(good, good))
        assertFalse(FeedValidator.newestAligned(good, bars(5, now - m15)))
        assertFalse(FeedValidator.newestAligned(good, emptyList()))
    }
}
