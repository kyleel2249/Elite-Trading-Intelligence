package com.scalper.bot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The order paths must judge a feed by the history and freshness the strategy was backtested on. */
class RetestDataRequirementsTest {
    private val m15 = 900_000L
    private val h1 = 3_600_000L
    private val now = 1_790_000_000_000L

    /** [count] closed bars whose newest bar opened [barsBehind] bars before the newest bar that has just closed. */
    private fun bars(count: Int, step: Long, barsBehind: Int = 0): List<Kline> {
        val newest = now / step * step - step - barsBehind * step
        return (0 until count).map { i -> Kline(newest - (count - 1 - i) * step, 1.1, 1.101, 1.099, 1.1, 1.0) }
    }

    @Test fun theValuesMatchTheStrategyAndTheBacktest() {
        assertEquals(145, RetestDataRequirements.MIN_BARS_15M)
        assertEquals(232, RetestDataRequirements.MIN_BARS_1H)
        assertEquals(260, RetestDataRequirements.FETCH_BARS_15M)
        assertEquals(400, RetestDataRequirements.FETCH_BARS_1H)
        assertEquals(1, RetestDataRequirements.MAX_SIGNAL_BAR_LAG)
        assertTrue(RetestDataRequirements.FETCH_BARS_15M >= RetestDataRequirements.MIN_BARS_15M)
        assertTrue(RetestDataRequirements.FETCH_BARS_1H >= RetestDataRequirements.MIN_BARS_1H)
    }

    @Test fun aThinFeedIsRejectedAndTheMinimumIsAccepted() {
        val stale = RetestDataRequirements.MAX_STALE_BARS_15M
        assertFalse(FeedValidator.validate(bars(RetestDataRequirements.MIN_BARS_15M - 1, m15), m15, RetestDataRequirements.MIN_BARS_15M, now, stale).ok)
        assertTrue(FeedValidator.validate(bars(RetestDataRequirements.MIN_BARS_15M, m15), m15, RetestDataRequirements.MIN_BARS_15M, now, stale).ok)
        // 201 hourly bars used to pass although the 200-period EMA was barely seeded.
        assertEquals("insufficient_history", FeedValidator.validate(bars(201, h1), h1, RetestDataRequirements.MIN_BARS_1H, now).reason)
        assertTrue(FeedValidator.validate(bars(RetestDataRequirements.MIN_BARS_1H, h1), h1, RetestDataRequirements.MIN_BARS_1H, now).ok)
    }

    @Test fun aSignalFeedMayBeOneBarLateButNotMore() {
        val stale = RetestDataRequirements.MAX_STALE_BARS_15M
        val min = RetestDataRequirements.MIN_BARS_15M
        // Newest closed bar is the one that just closed (0 behind) or one behind: usable.
        assertTrue(FeedValidator.validate(bars(min, m15, barsBehind = 0), m15, min, now, stale).ok)
        assertTrue(FeedValidator.validate(bars(min, m15, barsBehind = 1), m15, min, now, stale).ok)
        // Two or more bars behind: the entry price would be stale (the server reports the same case as stale_signal_bar).
        assertEquals("stale_feed", FeedValidator.validate(bars(min, m15, barsBehind = 2), m15, min, now, stale).reason)
        assertEquals("stale_feed", FeedValidator.validate(bars(min, m15, barsBehind = 3), m15, min, now, stale).reason)
    }
}
