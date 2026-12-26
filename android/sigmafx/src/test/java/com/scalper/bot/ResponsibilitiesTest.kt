package com.scalper.bot

import com.scalper.bot.engine.AlphaAgentPersona
import com.scalper.bot.engine.Responsibilities
import com.scalper.bot.engine.ScalperBotPersona
import com.scalper.bot.trading.DayTradingBotPersona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsibilitiesTest {
    @Test fun dayAgentsMatchAssignedResponsibilities() {
        DayTradingBotPersona.values().forEach { assertEquals(Responsibilities.forDay(it), it.strategy) }
        assertEquals(DayTradingBotPersona.values().size, Responsibilities.day.size)
    }

    @Test fun scalperBotsMatchAssignedResponsibilities() {
        ScalperBotPersona.values().forEach { assertEquals(Responsibilities.forBot(it), it.specialization) }
        assertEquals(ScalperBotPersona.values().size, Responsibilities.bots.size)
    }

    @Test fun alphaAgentsMatchAssignedResponsibilities() {
        AlphaAgentPersona.values().forEach { assertEquals(Responsibilities.forAgent(it), it.specialization) }
        assertEquals(AlphaAgentPersona.values().size, Responsibilities.agents.size)
    }

    @Test fun criticIsRegistered() {
        assertTrue(Responsibilities.all.containsKey(Responsibilities.CRITIC_ID))
        assertEquals(21 + 1, Responsibilities.all.size)
    }
}
