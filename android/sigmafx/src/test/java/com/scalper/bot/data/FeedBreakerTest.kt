package com.scalper.bot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FeedBreakerTest {
    private val now = 1_790_000_000_000L
    @Before fun clean() = FeedBreaker.reset()

    @Test fun aFailingFeedBacksOffExponentiallyUpToACap() {
        assertEquals(0L, FeedBreaker.waitMs("k", now))
        FeedBreaker.failure("k", "http_500", now)
        assertTrue(FeedBreaker.waitMs("k", now + 1_000) > 0L)
        assertEquals("http_500", FeedBreaker.reason("k"))
        assertEquals(0L, FeedBreaker.waitMs("k", now + FeedBreaker.BASE_MS + 1))
        FeedBreaker.failure("k", "http_500", now + 40_000)
        assertTrue("the second failure waits longer", FeedBreaker.waitMs("k", now + 40_000 + FeedBreaker.BASE_MS + 1) > 0L)
        repeat(40) { FeedBreaker.failure("big", "x", now) }
        assertTrue(FeedBreaker.waitMs("big", now) <= FeedBreaker.MAX_MS)
    }

    @Test fun aRepeatedFailureIsReportedOncePerStreakNotThousandsOfTimes() {
        FeedBreaker.failure("k", "stale_feed", now)
        assertEquals(true to 0, FeedBreaker.shouldReport("k", now))
        var reported = 0
        repeat(500) { if (FeedBreaker.shouldReport("k", now + 1_000 + it).first) reported++ }
        assertEquals("500 identical failures produced no extra report", 0, reported)
        assertEquals(true to 500, FeedBreaker.shouldReport("k", now + FeedBreaker.REPORT_EVERY_MS + 5))
    }

    @Test fun successClearsTheCooldown() {
        FeedBreaker.failure("k", "x", now)
        FeedBreaker.success("k")
        assertEquals(0L, FeedBreaker.waitMs("k", now))
        assertFalse(FeedBreaker.shouldReport("k", now).first)
    }
}
