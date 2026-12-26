package com.scalper.bot

import com.scalper.bot.lab.LabSchedule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTestScheduleTest {
    private val hour = 3_600_000L
    private val now = 1_000L * hour

    @Test fun runsWhenStaleAndNotJustAttempted() {
        assertTrue(LabSchedule.backtestDue(now, 0L, 0L))
        assertTrue(LabSchedule.backtestDue(now, now - 6 * hour, now - hour))
    }

    @Test fun skipsRecentResultsAndRecentFailures() {
        assertFalse(LabSchedule.backtestDue(now, now - hour, 0L))
        assertFalse(LabSchedule.backtestDue(now, 0L, now - 60_000L))
    }
}
