package com.scalper.bot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthStatusTest {
    @Test fun anonymousSessionIsLabelledAnonymous() {
        val s = AuthStatus(AuthPhase.SIGNED_IN, uid = "abcdef1234567890", anonymous = true)
        assertTrue(s.isSignedIn)
        assertTrue(s.summary().contains("anonymously"))
        assertTrue(s.summary().contains("abcdef…7890"))
    }

    @Test fun emailSessionShowsTheAddress() {
        val s = AuthStatus(AuthPhase.SIGNED_IN, uid = "u1", anonymous = false, email = "a@b.co")
        assertTrue(s.summary().contains("a@b.co"))
        assertFalse(s.summary().contains("anonymously"))
    }

    @Test fun failureShowsReasonAndAutomaticRetry() {
        val s = AuthStatus(AuthPhase.FAILED, message = "No connection", retryInSeconds = 5)
        assertFalse(s.isSignedIn)
        assertTrue(s.summary().contains("No connection"))
        assertTrue(s.summary().contains("retrying"))
    }

    @Test fun shortUidHandlesEdgeCases() {
        assertEquals("no id", AuthStatus.shortUid(null))
        assertEquals("no id", AuthStatus.shortUid(" "))
        assertEquals("short", AuthStatus.shortUid("short"))
    }
}
