package com.scalper.bot

import com.scalper.bot.agents.SessionEvidence
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.TradingSession
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.EntryPolicyMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryPolicyTest {
    @After fun restore() = EntryPolicy.reset()

    private val unconfirmed = SessionEvidence(bias = "long", marketDataFresh = true, spreadBps = 2.0, expectedSlippageBps = 1.0)

    private fun gate(session: TradingSession?, evidence: SessionEvidence = unconfirmed, eventBlocked: Boolean = false) =
        SessionRuntime.evaluate(session, evidence, "trend", true, eventBlocked, "LONG")

    @Test
    fun strictUntilAttachedThenOpenWithoutASavedChoice() {
        assertFalse(EntryPolicy.open)
        EntryPolicy.attach(null) {}
        assertTrue(EntryPolicy.open)
    }

    @Test
    fun theSavedChoiceIsKept() {
        var saved: String? = null
        EntryPolicy.attach(null) { saved = it }
        EntryPolicy.select(EntryPolicyMode.STRICT)
        assertEquals("STRICT", saved)
        EntryPolicy.attach(saved) {}
        assertFalse(EntryPolicy.open)
    }

    @Test
    fun bypassCountsOnlyInOpen() {
        assertFalse(EntryPolicy.bypass("Breaker"))
        EntryPolicy.attach(null) {}
        assertTrue(EntryPolicy.bypass("Breaker"))
        assertTrue(EntryPolicy.bypass("Breaker"))
        assertEquals(listOf("Breaker" to 2), EntryPolicy.passedThrough())
    }

    @Test
    fun strictRefusesASetupWithoutConfirmations() {
        assertFalse(gate(TradingSession.NEW_YORK).allowed)
        assertFalse(gate(TradingSession.LONDON).allowed)
    }

    @Test
    fun openAllowsItAndListsWhatWasMissing() {
        EntryPolicy.attach(null) {}
        val result = gate(TradingSession.NEW_YORK)
        assertTrue(result.allowed)
        assertTrue("verified_cvd_and_tape_required" in result.advisories)
        assertTrue(gate(TradingSession.LONDON).allowed)
    }

    @Test
    fun openStillBlocksProtections() {
        EntryPolicy.attach(null) {}
        assertFalse(gate(null).allowed)
        assertTrue(gate(TradingSession.NEW_YORK, eventBlocked = true).allowed)
        assertFalse(gate(TradingSession.NEW_YORK, unconfirmed.copy(spreadBps = 40.0)).allowed)
        assertFalse(gate(TradingSession.NEW_YORK, unconfirmed.copy(expectedSlippageBps = 40.0)).allowed)
        assertFalse(gate(TradingSession.NEW_YORK, unconfirmed.copy(marketDataFresh = false)).allowed)
        assertFalse(gate(TradingSession.NEW_YORK, unconfirmed.copy(spreadBps = null)).allowed)
        assertFalse(gate(TradingSession.NEW_YORK, unconfirmed.copy(expectedSlippageBps = null)).allowed)
    }

    @Test
    fun openNeverReversesAConfirmedDirectionalBiasWithoutReversalEvidence() {
        EntryPolicy.attach(null) {}
        val bearish = unconfirmed.copy(bias = "short", setupDirection = "short", marketIntelligenceAvailable = true)
        val result = SessionRuntime.evaluate(TradingSession.LONDON, bearish, "trend", false, false, "LONG")
        assertFalse(result.allowed)
        assertTrue(result.reasons.contains("15m_bias_conflicts_with_entry"))
        assertTrue(result.reasons.contains("sweep_setup_points_the_other_way"))
    }

    @Test
    fun openAllowsCountertrendOnlyWithCompleteReversalEvidence() {
        EntryPolicy.attach(null) {}
        val reversal = unconfirmed.copy(
            bias = "short", setupDirection = "long", sweep = true, reclaim = true, displacement = true,
            fvg = true, bosConfirmed = true, retest = true, cvdConfirmed = true, tapeAggressionConfirmed = true,
            marketIntelligenceAvailable = true
        )
        val result = SessionRuntime.evaluate(TradingSession.LONDON, reversal, "trend", false, false, "LONG")
        assertTrue(result.reasons.toString(), result.allowed)
    }
}
