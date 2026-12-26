package com.scalper.bot

import com.scalper.bot.desk.AgentSignal
import com.scalper.bot.desk.AgentStatus
import com.scalper.bot.desk.AgentStyle
import com.scalper.bot.desk.Department
import com.scalper.bot.desk.DeskAgent
import com.scalper.bot.desk.DeskCycle
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.OutcomeSource
import com.scalper.bot.desk.ShadowBook
import com.scalper.bot.desk.SignalMode
import com.scalper.bot.desk.StyleParams
import com.scalper.bot.desk.TradingDesk
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class ShadowBookTest {
    private val params = StyleParams(8, 30, 0.0, 1.0, 2.0, 5) // 1% stop, 2% target, 5 bar limit
    private val agent = DeskAgent("day_trend", AgentStyle.TREND_FOLLOWING, params, AgentStatus.PROBATION, 0L)
    private val agents = mapOf(agent.id to agent)

    private fun signal(direction: Int) =
        AgentSignal(agent.id, agent.style, Department.DAY_TRADING, direction, 60, 1.0, SignalMode.FORWARD_ONLY, MarketRegime.TRENDING)

    /** Bars at 5 minute spacing starting at index [from]; each row is open, high, low, close. */
    private fun bars(from: Int, vararg rows: DoubleArray): Series {
        val n = rows.size
        return Series(
            LongArray(n) { (from + it) * 300_000L }, DoubleArray(n) { rows[it][0] }, DoubleArray(n) { rows[it][1] },
            DoubleArray(n) { rows[it][2] }, DoubleArray(n) { rows[it][3] }, DoubleArray(n) { 100.0 }
        )
    }

    private fun bar(o: Double, h: Double, l: Double, c: Double) = doubleArrayOf(o, h, l, c)

    private fun openLong(book: ShadowBook): Double {
        val opened = book.open("BTCUSDT", listOf(signal(1)), agents, 0L, 100.0, 300_000L, 1L)
        assertEquals(1, opened.size)
        return opened[0].entry
    }

    @Test fun targetHitEndsInAWin() {
        val book = ShadowBook()
        openLong(book)
        val out = book.resolve("BTCUSDT", bars(1, bar(100.0, 101.0, 99.5, 100.5), bar(100.5, 102.5, 100.4, 102.0)))
        assertEquals(1, out.size)
        assertEquals("TP", out[0].exitReason)
        assertTrue(out[0].pct > 1.5 && out[0].pct < 2.0) // 2% less costs
        assertEquals(OutcomeSource.SHADOW, out[0].source)
        assertEquals(0, book.openCount())
    }

    @Test fun structuralStopClosesADipThroughItEvenIfTheSameBarReachesTarget() {
        val book = ShadowBook()
        openLong(book)
        // Low 98.5 is past the 1% stop. Within one bar the stop is assumed to come first.
        val out = book.resolve("BTCUSDT", bars(1, bar(100.0, 103.0, 98.5, 100.0)))
        assertEquals("SL", out.single().exitReason)
        assertTrue(out.single().pct < 0.0)
    }

    @Test fun profitLockTrailingStopArmsPersistsAndExits() {
        val book = ShadowBook()
        openLong(book)
        // Close at +0.58R arms the break-even profit lock, carried through a save/restore.
        assertTrue(book.resolve("BTCUSDT", bars(1, bar(100.0, 100.7, 99.9, 100.6))).isEmpty())
        val restored = ShadowBook.decode(book.encode())
        assertTrue(restored.openPositions().single().trailStop > restored.openPositions().single().entry)
        val out = restored.resolve("BTCUSDT", bars(1, bar(100.0, 100.7, 99.9, 100.6), bar(100.5, 100.6, 99.0, 99.2)))
        assertEquals("TRAIL", out.single().exitReason)
        assertTrue("exits near break-even, not at the planned -1% stop", out.single().pct > -0.1)
    }

    @Test fun legacySavedPositionsWithoutTrailingStateStartUnarmed() {
        val legacy = "P\tday_trend\tBTCUSDT\t1\t100.0\t99.0\t102.0\t5\t1\t300000\tTRENDING\t0\t299999\n"
        val p = ShadowBook.decode(legacy).openPositions().single()
        assertTrue(p.trailStop.isNaN())
        assertEquals(100.0, p.bestClose, 0.0)
    }

    @Test fun shortTradesMirrorLongs() {
        val book = ShadowBook()
        val opened = book.open("BTCUSDT", listOf(signal(-1)), agents, 0L, 100.0, 300_000L, 1L)
        assertTrue(opened[0].sl > opened[0].entry && opened[0].tp < opened[0].entry)
        val out = book.resolve("BTCUSDT", bars(1, bar(100.0, 100.2, 97.5, 98.0)))
        assertEquals("TP", out.single().exitReason)
        assertTrue(out.single().pct > 0.0)
    }

    @Test fun holdingLimitClosesAtTheBarClose() {
        val book = ShadowBook()
        openLong(book)
        val under = Array(5) { bar(100.0, 100.3, 99.8, 100.0) }
        assertTrue("the time limit never closes a trade that is not in profit", book.resolve("BTCUSDT", bars(1, *under)).isEmpty())
        val flat = Array(6) { if (it < 5) under[it] else bar(100.0, 100.5, 99.9, 100.4) }
        val out = book.resolve("BTCUSDT", bars(1, *flat))
        assertEquals("TIME", out.single().exitReason)
    }

    @Test fun barsAreOnlyAppliedOnce() {
        val book = ShadowBook()
        openLong(book)
        val first = bars(1, bar(100.0, 100.3, 99.8, 100.1), bar(100.1, 100.4, 99.9, 100.2))
        assertTrue(book.resolve("BTCUSDT", first).isEmpty())
        assertTrue(book.resolve("BTCUSDT", first).isEmpty())
        // Held for two bars so far; three more flat bars reach the five bar limit, not more.
        val more = bars(1, bar(100.0, 100.3, 99.8, 100.1), bar(100.1, 100.4, 99.9, 100.2), bar(100.2, 100.4, 100.0, 100.2), bar(100.2, 100.4, 100.0, 100.2), bar(100.2, 100.5, 100.0, 100.4))
        assertEquals("TIME", book.resolve("BTCUSDT", more).single().exitReason)
    }

    @Test fun oneTradePerAgentAndSignalCandle() {
        val book = ShadowBook()
        openLong(book)
        assertTrue(book.open("BTCUSDT", listOf(signal(1)), agents, 300_000L, 100.0, 600_000L, 2L).isEmpty()) // already open
        book.resolve("BTCUSDT", bars(1, bar(100.0, 103.0, 99.9, 102.5)))
        assertTrue(book.open("BTCUSDT", listOf(signal(1)), agents, 0L, 100.0, 300_000L, 3L).isEmpty()) // same signal candle
        assertEquals(1, book.open("BTCUSDT", listOf(signal(1)), agents, 600_000L, 100.0, 900_000L, 3L).size)
    }

    @Test fun agentsWithoutParamsOrInvalidPricesDoNotTrade() {
        val book = ShadowBook()
        val bare = mapOf(agent.id to agent.copy(params = null))
        assertTrue(book.open("X", listOf(signal(1)), bare, 0L, 100.0, 1L, 1L).isEmpty())
        assertTrue(book.open("X", listOf(signal(1)), agents, 0L, Double.NaN, 1L, 1L).isEmpty())
        assertTrue(book.open("X", listOf(signal(1)), agents, 0L, 0.0, 1L, 1L).isEmpty())
    }

    @Test fun suspendedAgentsLoseTheirOpenTrades() {
        val book = ShadowBook()
        openLong(book)
        book.dropInactive(mapOf(agent.id to agent.copy(status = AgentStatus.SUSPENDED)))
        assertEquals(0, book.openCount())
    }

    @Test fun codecRoundTripsOpenTradesAndSeenSignals() {
        val book = ShadowBook()
        openLong(book)
        val back = ShadowBook.decode(book.encode())
        assertEquals(book.openPositions(), back.openPositions())
        assertTrue(back.open("BTCUSDT", listOf(signal(1)), agents, 0L, 100.0, 300_000L, 9L).isEmpty())
        assertEquals(0, ShadowBook.decode("garbage\nP\t1").openCount())
        assertEquals(0, ShadowBook.decode(null).openCount())
    }

    // ---- full cycle ----

    private fun walk(n: Int, seed: Long): Series {
        val r = java.util.Random(seed)
        var p = 100.0
        val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n)
        for (i in 0 until n) {
            o[i] = p
            p *= 1.0 + (r.nextDouble() - 0.5) * 0.012 + 0.0004 * Math.sin(i / 40.0)
            c[i] = p
            h[i] = max(o[i], c[i]) * (1.0 + r.nextDouble() * 0.002)
            l[i] = min(o[i], c[i]) * (1.0 - r.nextDouble() * 0.002)
        }
        return Series(LongArray(n) { it * 300_000L }, o, h, l, c, DoubleArray(n) { 800.0 + r.nextDouble() * 400.0 })
    }

    private fun prefix(s: Series, n: Int) = s.slice(0, n)

    private fun liveDesk(): TradingDesk {
        val agents = AgentStyle.values().map {
            DeskAgent("${it.department.name.lowercase()}_${it.name.lowercase()}", it, it.range.sample(java.util.Random(5L)), AgentStatus.ACTIVE, 0L)
        }
        return TradingDesk(agents)
    }

    @Test fun cycleKeepsItsInvariantsWhileTheMarketMoves() {
        val s = walk(900, 21L)
        val desk = liveDesk()
        val book = ShadowBook()
        var opened = 0
        var closed = 0
        for (n in 250..900) {
            val r = DeskCycle.step(desk, book, "BTCUSDT", prefix(s, n), n * 300_000L) ?: continue
            opened += r.opened.size
            closed += r.closed.size
            r.closed.forEach { assertEquals(OutcomeSource.SHADOW, it.source); assertTrue(it.pct.isFinite()) }
            val perAgent = book.openPositions().groupBy { it.agentId }
            perAgent.values.forEach { assertEquals(1, it.size) }
        }
        assertTrue("the agents should have traded at least once", opened > 0)
        assertEquals(opened, closed + book.openCount())
        assertEquals(closed, desk.outcomes().size)
    }

    @Test fun theFormingCandleNeverChangesSignals() {
        val s = walk(500, 33L)
        val a = prefix(s, 400)
        val b = Series(a.t.copyOf(), a.o.copyOf(), a.h.copyOf(), a.l.copyOf(), a.c.copyOf(), a.v.copyOf())
        val last = b.size - 1
        b.h[last] = b.o[last] * 1.5; b.l[last] = b.o[last] * 0.5; b.c[last] = b.o[last] * 1.4
        val d1 = liveDesk(); val d2 = liveDesk()
        val r1 = DeskCycle.step(d1, ShadowBook(), "ETHUSDT", a, 1L)!!
        val r2 = DeskCycle.step(d2, ShadowBook(), "ETHUSDT", b, 1L)!!
        assertEquals(r1.scan.signals.map { it.agentId to it.direction }, r2.scan.signals.map { it.agentId to it.direction })
        assertEquals(r1.scan.regime.regime, r2.scan.regime.regime)
    }

    @Test fun suspendedAgentsDoNotOpenNewTrades() {
        val s = walk(600, 8L)
        val desk = TradingDesk(listOf(agent.copy(status = AgentStatus.SUSPENDED)))
        val book = ShadowBook()
        for (n in 250..600) DeskCycle.step(desk, book, "SOLUSDT", prefix(s, n), n * 300_000L)
        assertFalse(book.openCount() > 0)
    }

    @Test fun tooLittleDataIsANoOp() {
        assertEquals(null, DeskCycle.step(liveDesk(), ShadowBook(), "X", walk(2, 1L), 1L))
    }

    @Test fun researchNotesSurviveARestartAndTheLogIsCapped() {
        val desk = TradingDesk(listOf(agent))
        desk.logResearch(42L, "Research: 1 agent(s) tried, 0 promoted")
        val back = com.scalper.bot.desk.DeskCodec.decode(com.scalper.bot.desk.DeskCodec.encode(desk))
        assertEquals(42L, back.events().last { it.kind == "RESEARCH" }.atMs)
        repeat(700) { desk.logResearch(it.toLong(), "x") }
        assertEquals(500, desk.events().size)
    }

    @Test fun outcomeHistoryIsCapped() {
        val desk = TradingDesk(listOf(agent))
        repeat(3100) { desk.record(com.scalper.bot.desk.Outcome(agent.id, it.toLong(), 0.1, "TP", MarketRegime.TRENDING, OutcomeSource.SHADOW), it.toLong()) }
        assertEquals(3000, desk.outcomes().size)
    }
}

