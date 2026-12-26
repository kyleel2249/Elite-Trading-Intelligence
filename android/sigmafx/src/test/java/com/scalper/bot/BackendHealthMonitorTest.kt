package com.scalper.bot

import com.scalper.bot.trading.BackendHealth
import com.scalper.bot.trading.BackendHealthMonitor
import com.scalper.bot.trading.BackendState
import com.scalper.bot.trading.backoffBaseMs
import com.scalper.bot.trading.classifyProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BackendHealthMonitorTest {
    @Before fun reset() = BackendHealthMonitor.resetForTest()

    private val state get() = BackendHealthMonitor.health.value

    // --- probe classification ---------------------------------------------------------------------------------------

    @Test fun healthyJsonAnswerIsOkAndCarriesTradingMode() {
        val o = classifyProbe(200, "{\"ok\":true,\"service\":\"jp-bots-api\",\"tradingMode\":\"forward\"}")
        assertTrue(o.ok)
        assertEquals("forward", o.mode)
    }

    @Test fun openAccessNeverBlocksOnCallerAuthorization() {
        val allowed = classifyProbe(200, """{"ok":true,"tradingMode":"live","liveUserAuthorized":true}""")
        assertTrue(allowed.ok)
        assertTrue(allowed.liveUserAuthorized)
        assertNull(allowed.liveBlocker)
        // A server that still reports the caller as unlisted must not stop the app: there is no sign-in or UID allowlist.
        val unlisted = classifyProbe(200, """{"ok":true,"tradingMode":"live","liveUserAuthorized":false}""")
        assertTrue(unlisted.ok)
        assertTrue(unlisted.liveUserAuthorized)
        assertNull(unlisted.liveBlocker)
    }

    @Test fun serverReadinessProblemsAreStillReported() {
        val o = classifyProbe(200, """{"ok":true,"tradingMode":"live","liveExecutionReady":false,"blockers":["Bitget API key, secret or passphrase is missing."]}""")
        assertTrue(o.ok)
        assertEquals("Bitget API key, secret or passphrase is missing.", o.liveBlocker)
    }

    @Test fun htmlWith200IsNotHealthy() {
        val o = classifyProbe(200, "<html><body>Sign in to Wi-Fi</body></html>")
        assertFalse(o.ok)
        assertNull(o.mode)
    }

    @Test fun backendReportingNotOkIsNotHealthy() {
        assertFalse(classifyProbe(200, "{\"ok\":false}").ok)
    }

    @Test fun nonSuccessStatusIsNotHealthy() {
        val o = classifyProbe(503, "{\"ok\":true}")
        assertFalse(o.ok)
        assertEquals("HTTP 503", o.detail)
    }

    // --- backoff ----------------------------------------------------------------------------------------------------

    @Test fun backoffDoublesFromTwoSecondsAndCapsAtSixtyFour() {
        assertEquals(2_000L, backoffBaseMs(0))
        assertEquals(2_000L, backoffBaseMs(1))
        assertEquals(4_000L, backoffBaseMs(2))
        assertEquals(8_000L, backoffBaseMs(3))
        assertEquals(64_000L, backoffBaseMs(6))
        assertEquals(64_000L, backoffBaseMs(50))
    }

    @Test fun offlineDelayStaysWithinTwentyPercentJitter() {
        repeat(200) {
            val base = backoffBaseMs(3)
            val d = BackendHealthMonitor.nextDelayMs(BackendHealth(state = BackendState.OFFLINE, consecutiveFailures = 3))
            assertTrue("delay $d outside [$base, ${base * 12 / 10}]", d >= base && d <= base * 12 / 10)
        }
    }

    @Test fun onlineAndDegradedPollingIntervals() {
        val online = BackendHealthMonitor.nextDelayMs(BackendHealth(state = BackendState.ONLINE))
        assertTrue(online in 15_000L..17_000L)
        assertEquals(6_000L, BackendHealthMonitor.nextDelayMs(BackendHealth(state = BackendState.DEGRADED)))
        assertEquals(6_000L, BackendHealthMonitor.nextDelayMs(BackendHealth(state = BackendState.UNKNOWN)))
    }

    // --- state machine ----------------------------------------------------------------------------------------------

    @Test fun coldStartIsUnknownButUsable() {
        assertEquals(BackendState.UNKNOWN, state.state)
        assertTrue(state.usable)
    }

    @Test fun backendFailureClearsStaleEgressButNeverRemovesAccess() {
        BackendHealthMonitor.applySuccess(100, "live", "Bitget blocked", egressBlocked = true, liveUserAuthorized = true, authorizedUid = "operator")
        assertTrue(state.egressBlocked)
        assertTrue(state.liveUserAuthorized)
        assertEquals("operator", state.liveAuthorizedUid)
        BackendHealthMonitor.applyFailure("health timeout")
        assertFalse(state.egressBlocked)
        assertTrue(state.liveUserAuthorized)
        assertTrue(state.liveBlocker?.contains("unavailable") == true)
    }

    @Test fun oneFailureDegradesTwoTakeItOffline() {
        BackendHealthMonitor.applyFailure("timeout")
        assertEquals(BackendState.DEGRADED, state.state)
        assertTrue(state.usable)
        BackendHealthMonitor.applyFailure("timeout")
        assertEquals(BackendState.OFFLINE, state.state)
        assertFalse(state.usable)
        assertEquals(2, state.consecutiveFailures)
    }

    @Test fun recoveryFromOfflineCountsAsReconnectAndFiresCallbackOnce() {
        var calls = 0
        BackendHealthMonitor.onReconnect = { calls++ }
        BackendHealthMonitor.applyFailure("down")
        BackendHealthMonitor.applyFailure("down")
        BackendHealthMonitor.applySuccess(120, "forward")
        assertEquals(BackendState.ONLINE, state.state)
        assertEquals(1, state.reconnects)
        assertEquals(1, calls)
        assertNotNull(state.lastReconnectAt)
        assertEquals(0, state.consecutiveFailures)
        assertEquals("forward", state.backendMode)

        BackendHealthMonitor.applySuccess(90, null)
        assertEquals(1, calls)
        assertEquals(1, state.reconnects)
        assertEquals("forward", state.backendMode) // a probe without a mode keeps the last known one
    }

    @Test fun aSingleBlipIsNotAReconnect() {
        var calls = 0
        BackendHealthMonitor.onReconnect = { calls++ }
        BackendHealthMonitor.applySuccess(100, null)
        BackendHealthMonitor.applyFailure("blip")
        BackendHealthMonitor.applySuccess(100, null)
        assertEquals(0, calls)
        assertEquals(0, state.reconnects)
        assertNull(state.lastReconnectAt)
    }

    @Test fun slowAnswerIsDegradedButUsable() {
        BackendHealthMonitor.applySuccess(3_000, null)
        assertEquals(BackendState.DEGRADED, state.state)
        assertTrue(state.usable)
    }

    @Test fun throwingReconnectListenerCannotBreakTheMonitor() {
        BackendHealthMonitor.onReconnect = { throw IllegalStateException("listener bug") }
        BackendHealthMonitor.applyFailure("down")
        BackendHealthMonitor.applyFailure("down")
        BackendHealthMonitor.applySuccess(100, null)
        assertEquals(BackendState.ONLINE, state.state)
        assertEquals(1, state.reconnects)
    }
}
