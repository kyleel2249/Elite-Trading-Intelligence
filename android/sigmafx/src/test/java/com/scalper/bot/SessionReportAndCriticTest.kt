package com.scalper.bot

import com.scalper.bot.agents.CriticDesk
import com.scalper.bot.agents.SessionEvidence
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.TradingSession as AgentTradingSession
import com.scalper.bot.agents.TradeContext
import com.scalper.bot.agents.TradeContexts
import com.scalper.bot.agents.TradeReport
import com.scalper.bot.history.EventType
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.history.SessionReport
import com.scalper.bot.trading.MarketCandle
import com.scalper.bot.trading.MarketRegime
import com.scalper.bot.trading.StrategyIndicatorLibrary
import com.scalper.bot.trading.TradingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

class SessionReportAndCriticTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun trade(at: Long, mode: String, usd: Double, symbol: String = "BTCUSDT", opened: Long = 0L) = TradeReport(
        "id$at$mode", at, symbol, "Bitget", "LONG", "S1", 100.0, 101.0, usd, usd, "TP HIT", "REAL", emptyList(), null,
        listOf("strategies voting: ema_trend"), mode, opened
    )

    @Test fun findsSessionsThatEndedInTheInterval() {
        val ended = SessionReport.ended(ms("2026-12-03T16:00:00Z"), ms("2026-12-03T23:00:00Z"))
        assertEquals(listOf(TradingSession.LONDON, TradingSession.NEW_YORK), ended.map { it.session })
        assertEquals(ms("2026-12-03T17:00:00Z"), ended[0].endMs)
        assertEquals(ms("2026-12-03T08:00:00Z"), ended[0].startMs)
        assertTrue(SessionReport.ended(ended[1].endMs, ms("2026-12-03T23:30:00Z")).isEmpty())
    }

    @Test fun emptySessionStillProducesAUsefulReportBody() {
        val window = SessionReport.ended(ms("2026-12-03T16:00:00Z"), ms("2026-12-03T17:00:00Z")).single()
        val text = SessionReport.lines(window, emptyList(), emptyList(), emptyList(), window.startMs, ZoneOffset.UTC).joinToString("\n")
        assertTrue(text.contains("No trades closed in this session."))
        assertTrue(text.contains("Session timezone: Europe/London"))
        assertTrue(text.contains("ACTIVITY (sessions, study, entries, reports) (0)"))
    }

    @Test fun reportActivityIsScopedToItsSessionAndStudyLead() {
        val window = SessionReport.ended(ms("2026-12-03T16:00:00Z"), ms("2026-12-03T17:00:00Z")).single()
        val events = listOf(
            JournalEvent(ms("2026-12-03T06:59:00Z"), EventType.STUDY, "BTCUSDT", "OLD PREVIOUS SESSION", emptyList()),
            JournalEvent(ms("2026-12-03T07:30:00Z"), EventType.STUDY, "BTCUSDT", "CURRENT PRESESSION", emptyList()),
            JournalEvent(ms("2026-12-03T12:00:00Z"), EventType.STUDY, "BTCUSDT", "CURRENT SESSION ACTIVITY", emptyList()),
            JournalEvent(ms("2026-12-03T17:01:00Z"), EventType.STUDY, "BTCUSDT", "CLOSE GRACE ACTIVITY", emptyList()),
            JournalEvent(ms("2026-12-03T17:03:00Z"), EventType.STUDY, "BTCUSDT", "LATE ACTIVITY", emptyList())
        )
        val text = SessionReport.lines(window, emptyList(), events, emptyList(), window.startMs, ZoneOffset.UTC).joinToString("\n")
        assertTrue(text.contains("CURRENT PRESESSION"))
        assertTrue(text.contains("CURRENT SESSION ACTIVITY"))
        assertTrue(text.contains("CLOSE GRACE ACTIVITY"))
        assertTrue(!text.contains("OLD PREVIOUS SESSION"))
        assertTrue(!text.contains("LATE ACTIVITY"))
        assertTrue(text.contains("ACTIVITY (sessions, study, entries, reports) (3)"))
    }

    @Test fun reportCoversTradesRewritesAndDiscards() {
        val window = SessionReport.ended(ms("2026-12-03T16:00:00Z"), ms("2026-12-03T17:00:00Z")).single()
        val trades = listOf(trade(ms("2026-12-03T10:00:00Z"), "FORWARD", 2.0), trade(ms("2026-12-03T11:00:00Z"), "LIVE", -1.0))
        val events = listOf(
            JournalEvent(ms("2026-12-03T12:00:00Z"), EventType.REWRITE, "BTCUSDT", "Critic rewrote a rule", listOf("rewritten rule: x")),
            JournalEvent(ms("2026-12-03T13:00:00Z"), EventType.DISCARDED, "BTCUSDT", "Discarded idea", emptyList())
        )
        val text = SessionReport.lines(window, trades, events, emptyList(), window.startMs, ZoneOffset.UTC).joinToString("\n")
        assertTrue(text.contains("LONDON SESSION REPORT"))
        assertTrue(text.contains("FORWARD: 1 trades, 1 wins"))
        assertTrue(text.contains("LIVE: 1 trades, 0 wins"))
        assertTrue(text.contains("strategies voting: ema_trend"))
        assertTrue(text.contains("CRITIC REWRITES (1)"))
        assertTrue(text.contains("IDEA DISCARD EVENTS (1)"))
        assertTrue(text.contains("REJECTED TRADES AND VETOES (0)"))
        assertTrue(SessionReport.hasContent(window, emptyList(), events))
        assertTrue(!SessionReport.hasContent(window, emptyList(), emptyList()))
    }

    @Test fun criticSeesForwardAndLiveTrades() {
        val all = listOf(trade(10L, "FORWARD", -1.0, opened = 5L), trade(20L, "LIVE", -2.0, opened = 15L), trade(30L, "LIVE", 3.0, "ETHUSDT"))
        val brief = CriticDesk.brief(all, "BTCUSDT", null)
        assertEquals(listOf(15L, 5L), brief.losingEntryTimes)
        assertTrue(brief.lines.first().contains("3 trades (2 Live); related: 2"))
        val nyTrade = trade(40L, "FORWARD", 5.0, "BTCUSDT").copy(entrySession = "NEW_YORK")
        val nyOnly = CriticDesk.brief(all + nyTrade, "BTCUSDT", null, session = "NEW_YORK")
        assertEquals("NEW_YORK", nyOnly.session)
        assertTrue(nyOnly.lines.none { it.contains("ASIA entries") })
    }

    @Test fun entryContextSurvivesRestartAndIsUsedOnce() {
        val f = File(tmp.newFolder(), "c.tsv")
        TradeContexts.init(f)
        TradeContexts.put("live", "BTCUSDT", "LONG", TradeContext(7L, listOf("strategies voting: a, b", "TP 1%")))
        TradeContexts.init(f)
        val ctx = TradeContexts.take("LIVE", "BTCUSDT", "LONG")!!
        assertEquals(7L, ctx.openedAtMs)
        assertEquals(2, ctx.details.size)
        assertNull(TradeContexts.take("LIVE", "BTCUSDT", "LONG"))
    }

    @Test fun everyBotAndAgentIsRepresentedInTheStrategyVote() {
        val candles = (0 until 120).map { i ->
            val base = 100.0 + i * 0.25
            MarketCandle(1_000_000L + i * 300_000L, base, base + 0.4, base - 0.2, base + 0.2, 100.0)
        }
        val ids = StrategyIndicatorLibrary.evaluate(candles, MarketRegime.TRENDING_UP).signals.map { it.strategyId }.toSet()
        listOf("nyx", "vega", "cipher", "razor", "pulse", "wraith", "vector", "shade").forEach { assertTrue(it, "bot_$it" in ids) }
        listOf("atlas", "lyra", "kestrel", "oracle", "titan", "solstice", "morpheus", "meridian").forEach { assertTrue(it, "agent_$it" in ids) }
    }
    @Test fun everySessionCanTradeLive() {
        assertEquals(listOf("bot_vega","bot_cipher","bot_nyx","bot_pulse","agent_atlas","agent_kestrel"), SessionRuntime.agents(AgentTradingSession.NEW_YORK))
        assertEquals(listOf("day_atlas","day_vega","bot_vega","bot_cipher","agent_lyra","agent_kestrel"), SessionRuntime.agents(AgentTradingSession.LONDON))
        assertTrue(SessionRuntime.agents(AgentTradingSession.ASIA).isNotEmpty())
        val evidence = SessionEvidence(
            bias="long", sweep=true, reclaim=true, displacement=true, fvg=true, retest=true,
            rangeRegime=true, vwapMeanReversion=true, liquidityRejection=true,
            cvdConfirmed=true, tapeAggressionConfirmed=true, spreadBps=4.0, bosConfirmed=true,
            expectedSlippageBps=5.0, marketDataFresh=true, marketIntelligenceAvailable=true
        )
        assertTrue(SessionRuntime.evaluate(AgentTradingSession.NEW_YORK,evidence,"trend",true,false).allowed)
        assertTrue(SessionRuntime.evaluate(AgentTradingSession.LONDON,evidence,"trend",true,false).allowed)
        listOf("trend","momentum","meanrev").forEach { family ->
            AgentTradingSession.values().forEach { assertTrue("$it $family", SessionRuntime.allowedFamily(it, family)) }
            assertTrue(family, SessionRuntime.evaluate(AgentTradingSession.ASIA,evidence,family,true,false).allowed)
        }
        assertEquals(3, com.scalper.bot.agents.Critic.MAX_HYPOTHESIS_EXPERIMENTS)
        assertEquals(3, com.scalper.bot.agents.CriticLab.MAX_EXPERIMENTS_PER_LOSS)
        val noRange = evidence.copy(rangeRegime = false, vwapMeanReversion = false, liquidityRejection = false)
        assertTrue(!SessionRuntime.evaluate(AgentTradingSession.ASIA,noRange,"meanrev",true,false).allowed)
    }

}
