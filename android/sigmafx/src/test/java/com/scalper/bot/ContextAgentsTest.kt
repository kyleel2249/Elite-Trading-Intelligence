package com.scalper.bot

import com.scalper.bot.agents.MarketContext
import com.scalper.bot.agents.toContextInputs
import com.scalper.bot.trading.CurrencyStrength
import com.scalper.bot.trading.PersonaStrategies
import com.scalper.bot.trading.SetupDirection
import com.scalper.bot.trading.fxPairName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextAgentsTest {
    private val live = MarketContext(null, null, null, 3, oracleMarketStatus = "ok", instrumentSymbol = "GBPUSDUSDT", calendarStatus = "ok",
        correlatedMarkets = mapOf("GBP/USD_CHANGE_PCT" to 0.6, "EUR/USD_CHANGE_PCT" to 0.2, "USD/JPY_CHANGE_PCT" to -0.4))

    private fun directions(m: MarketContext?) = PersonaStrategies.contextVotes(m?.toContextInputs()).associate { it.strategyId to it.direction }

    @Test fun oracleAndMeridianVoteWithLiveData() {
        assertEquals(mapOf("agent_oracle" to SetupDirection.LONG, "agent_meridian" to SetupDirection.LONG), directions(live))
    }

    @Test fun theyAbstainWithoutDataOrInsideAnEventWindow() {
        assertTrue(directions(null).values.all { it == SetupDirection.NEUTRAL })
        assertTrue(directions(live.copy(economicEventBlocked = true)).values.all { it == SetupDirection.NEUTRAL })
        assertTrue(directions(live.copy(oracleMarketStatus = "unavailable", correlatedMarkets = emptyMap())).values.all { it == SetupDirection.NEUTRAL })
    }

    @Test fun contractNamesMapToCurrencyPairs() {
        assertEquals("GBP/USD", fxPairName("GBPUSDUSDT"))
        assertEquals("EUR/USD", fxPairName("EURUSDT"))
        assertEquals("USD/JPY", fxPairName("USDJPYUSDT"))
        assertNull(fxPairName("BTCUSDT"))
        assertNull(fxPairName("XAUTUSDT"))
    }

    @Test fun strengthCreditsTheBaseAndDebitsTheQuote() {
        val s = CurrencyStrength.of(live.correlatedMarkets)
        assertEquals(0.6, s.getValue("GBP"), 1e-9)
        assertEquals(-0.4, s.getValue("USD"), 1e-9)
        assertEquals(0.4, s.getValue("JPY"), 1e-9)
        assertEquals("GBP", CurrencyStrength.ranked(live.correlatedMarkets).first().first)
    }
}
