package com.scalper.bot.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillRegistryTest {
    @Test fun everyAgentReceivesSharedCoreAndSpecialistSkills() {
        assertTrue(SkillRegistry.knownAgentIds().containsAll(setOf(
            "day_atlas", "day_vega", "day_vector", "day_lyra", "day_sage",
            "bot_vega", "bot_cipher", "bot_nyx", "bot_pulse", "bot_wraith", "bot_shade",
            "bot_morpheus", "bot_razor", "bot_titan", "bot_solstice",
            "agent_atlas", "agent_kestrel", "agent_lyra", "oracle", "meridian", "critic",
            "solstice", "titan", "execution_agent", "internal_audit", "scalping_squad", "day_trading_squad"
        )))
        SkillRegistry.knownAgentIds().forEach { id ->
            val loaded = SkillRegistry.forAgent(id)
            assertTrue(loaded.containsAll(SkillRegistry.shared))
            assertTrue(loaded.size > SkillRegistry.shared.size)
        }
    }
    @Test fun forexDaySquadHasDistinctSpecialistPacks() {
        val cycle = SkillRegistry.forCycle("day_vector", listOf("day_atlas", "day_vega", "day_vector", "day_lyra", "day_sage"))
        assertEquals(5, cycle.size)
        assertTrue(cycle.getValue("day_vector").contains("breakout-and-retest"))
        assertTrue(cycle.getValue("day_vega").contains("cvd-analysis"))
        assertTrue(cycle.getValue("day_sage").contains("predictive-model-validation"))
    }
    @Test fun displayNamesLoadTheSeatedAgentsSpecialistSkills() {
        val newYork = listOf("bot_vega", "bot_cipher", "agent_atlas")
        val london = listOf("day_atlas", "day_vega", "bot_vega")
        val cycle = SkillRegistry.forCycle("Cipher", newYork)
        assertEquals(newYork.size, cycle.size) // no extra "cipher" entry holding only the shared skills
        assertTrue(cycle.getValue("bot_cipher").contains("tape-reading"))
        assertEquals("agent_atlas", SkillRegistry.resolve("Atlas", newYork))
        assertEquals("day_atlas", SkillRegistry.resolve("Atlas", london))
        assertEquals("day_vega", SkillRegistry.resolve("Vega", london))
        assertEquals("internal_audit", SkillRegistry.resolve("InternalAudit"))
        assertEquals("nobody", SkillRegistry.resolve("Nobody"))
    }
    @Test fun tradingAgentsMayPlaceOrdersAndReviewersMayNot() {
        for (agent in listOf("Cipher", "day_vega", "Oracle", "Morpheus", "execution_agent")) {
            assertFalse(agent + " cannot place simulated orders", SkillRegistry.canPlaceOrders(agent, live = false))
            assertTrue(agent, SkillRegistry.canPlaceOrders(agent, live = true))
        }
        for (reviewer in listOf("Critic", "InternalAudit")) {
            assertFalse(SkillRegistry.canPlaceOrders(reviewer, live = false))
            assertFalse(SkillRegistry.canPlaceOrders(reviewer, live = true))
        }
    }
    @Test fun noAgentReceivesForwardOrderPermission() {
        SkillRegistry.knownAgentIds().forEach { agent ->
            assertFalse(agent, SkillRegistry.forAgent(agent).contains("forward-trading"))
            assertFalse(agent, SkillRegistry.canPlaceOrders(agent, live = false))
        }
    }
    @Test fun registryIsVersioned() {
        assertTrue(SkillRegistry.VERSION.isNotBlank())
    }
}
