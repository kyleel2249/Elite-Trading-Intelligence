package com.scalper.bot.trading

import com.scalper.bot.data.StreamEvent
import com.scalper.bot.data.StreamParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEdgeTest {
    private fun tape(share: Double, change: Double) = TapeReading(50, share, 0.0, 0.0, 0.0, change)

    @Test
    fun absorbedAggressionBlocksOnlyThatSide() {
        assertNotNull(MarketPressure.refusal("LONG", tape(0.8, 0.0), null, null))
        assertNull(MarketPressure.refusal("LONG", tape(0.8, 0.3), null, null))
        assertNotNull(MarketPressure.refusal("SHORT", tape(0.2, 0.0), null, null))
        assertNull(MarketPressure.refusal("SHORT", tape(0.8, 0.0), null, null))
    }

    @Test
    fun liquidationCascadeAndUnwindBlockEntries() {
        val window = LiquidationWindow()
        window.add(Liquidation("BTCUSDT", true, 400_000.0, 1_000L), 1_000L)
        assertNotNull(MarketPressure.refusal("LONG", null, window.totals("BTCUSDT", 2_000L), null))
        assertNull(MarketPressure.refusal("SHORT", null, window.totals("BTCUSDT", 2_000L), null))
        assertEquals(0.0, window.totals("BTCUSDT", 700_000L).first, 0.0)
        val oi = OpenInterestTrack()
        oi.add("ETHUSDT", 0L, 1000.0, 100.0)
        oi.add("ETHUSDT", 180_000L, 980.0, 100.5)
        assertNotNull(MarketPressure.refusal("LONG", null, null, oi.change("ETHUSDT", 180_000L)))
        assertNull(MarketPressure.refusal("SHORT", null, null, oi.change("ETHUSDT", 180_000L)))
    }

    @Test
    fun partialExitNeedsOneRAndTwoTradableHalves() {
        assertNull(LivePartial.quantity("LONG", 100.0, 100.3, 0.5, 2.0, 0.1, 0.1))
        assertEquals(1.0, LivePartial.quantity("LONG", 100.0, 100.6, 0.5, 2.0, 0.1, 0.1)!!, 1e-9)
        assertEquals(1.0, LivePartial.quantity("SHORT", 100.0, 99.4, 0.5, 2.0, 0.1, 0.1)!!, 1e-9)
        assertNull(LivePartial.quantity("LONG", 100.0, 101.0, 0.5, 0.1, 0.1, 0.1))
        assertTrue(LivePartial.breakevenStop("LONG", 100.0, 0.01) > 100.0)
        assertTrue(LivePartial.breakevenStop("SHORT", 100.0, 0.01) < 100.0)
    }

    @Test
    fun streamPushesAreParsed() {
        val trades = StreamParsers.parse("""{"action":"update","arg":{"instType":"USDT-FUTURES","channel":"trade","instId":"BTCUSDT"},"data":[{"ts":"1","price":"100","size":"2","side":"buy","tradeId":"7"}]}""")
        assertEquals(1, (trades as StreamEvent.Trades).prints.size)
        val book = StreamParsers.parse("""{"arg":{"channel":"books15","instId":"BTCUSDT"},"data":[{"asks":[["101","1"]],"bids":[["99","1"]]}]}""")
        assertEquals(99.0, (book as StreamEvent.Book).book.bids.first().price, 0.0)
        val liq = StreamParsers.parse("""{"arg":{"instType":"usdt-futures","topic":"liquidation"},"data":[{"symbol":"BTCUSDT","side":"buy","price":"100","amount":"5000","ts":"9"}]}""")
        assertTrue((liq as StreamEvent.Liquidations).events.single().longLiquidated)
        assertNull(StreamParsers.parse("pong"))
    }

    @Test
    fun calendarKeepsHighImpactDollarEvents() {
        val body = """[{"title":"CPI","country":"USD","date":"2026-12-10T08:30:00-05:00","impact":"High"},{"title":"x","country":"EUR","date":"2026-12-10T08:30:00-05:00","impact":"High"},{"title":"y","country":"USD","date":"bad","impact":"High"}]"""
        val events = CalendarFeed.parse(body)!!
        assertEquals("USD CPI", events.single().label)
        assertNull(CalendarFeed.parse("<html>"))
    }

    @Test
    fun remoteCommandsOnlyObeyTheOwner() {
        val stop = RemoteUpdate(1, "42", 0, "/stop")
        assertEquals(RemoteCommand.Stop, RemoteCommands.accept(stop, "42", 10_000))
        assertNull(RemoteCommands.accept(stop, "43", 0))
        assertNull(RemoteCommands.accept(RemoteUpdate(2, "42", 0, "/resume"), "42", 10_000))
        assertEquals(RemoteCommand.Pause(30), RemoteCommands.parse("/pause@mybot 30"))
        val updates = RemoteCommands.parseUpdates("""{"ok":true,"result":[{"update_id":5,"message":{"chat":{"id":42},"date":3,"text":"/status"}}]}""")
        assertEquals("42", updates.single().chatId)
    }

    @Test
    fun heatmapAveragesByPairAndSession() {
        fun t(pct: Double) = DeptTrade(0, TradingDept.DAY, "BTCUSDT", false, pct, emptyList(), "London")
        assertEquals(HeatCell(2, 0.5), Heatmap.cells(listOf(t(1.0), t(0.0)))["BTCUSDT" to "London"])
    }
}
