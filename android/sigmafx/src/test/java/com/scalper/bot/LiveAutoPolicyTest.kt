package com.scalper.bot

import com.scalper.bot.trading.LiveAutoPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class LiveAutoPolicyTest {
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun perpetualHasNoWeekendClosure() {
        for (time in listOf("2026-12-04T23:59:59Z", "2026-12-05T00:00:00Z", "2026-12-06T23:59:59Z", "2026-12-07T00:00:00Z")) {
            assertFalse(LiveAutoPolicy.weekendClosed(at(time)))
        }
    }

    @Test fun readyDuringAnActiveSessionReportsNothing() {
        assertEquals(emptyList<String>(), LiveAutoPolicy.blockers(at("2026-12-07T10:00:00Z"), true, true, true))
    }

    @Test fun staleProviderContextIsNotAnExecutionBlocker() {
        val out = LiveAutoPolicy.blockers(at("2026-12-07T10:00:00Z"), true, true, false)
        assertEquals(emptyList<String>(), out)
    }

    @Test fun onlyOperationalRequirementsAreReported() {
        val out = LiveAutoPolicy.blockers(at("2026-12-05T10:00:00Z"), false, false, false)
        assertEquals(emptyList<String>(), out)
    }
}
