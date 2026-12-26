package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentControlBookTest {
    private fun AgentControlBook.trade(mode: String, pnl: Double): String? {
        opened(AgentTicket("Cipher", mode, "SOLUSDT", "LONG", 1_000_000L))
        return closed(mode, "SOLUSDT", "LONG", pnl, 2_000_000L)
    }

    @Test fun switchesAreOffOrLiveOnly() {
        val book = AgentControlBook()
        assertNull(book.refusal("Cipher", live = true))
        book.setSwitch("Cipher", AgentSwitch.OFF)
        assertNotNull(book.refusal("Cipher", live = true))
        book.setSwitch("Cipher", AgentSwitch.LIVE)
        assertNull(book.refusal("Cipher", live = true))
        assertNull(book.refusal("Vega", live = true))
    }

    @Test fun liveLossDisablesAgentUntilManualRestore() {
        val book = AgentControlBook()
        book.setLossLimit(10.0)
        assertNull(book.trade("live", 4.0))
        assertNull(book.trade("live", -6.0))
        assertNotNull(book.trade("live", -4.0))
        assertNotNull(book.refusal("Cipher", live = true))
        assertNull(book.trade("forward", 100.0))
        assertNotNull(book.refusal("Cipher", live = true))
        book.restore("Cipher")
        assertNull(book.refusal("Cipher", live = true))
    }

    @Test fun noLimitMeansNoDemotionAndUnknownClosesAreIgnored() {
        val book = AgentControlBook()
        assertNull(book.trade("live", -1000.0))
        assertNull(book.refusal("Cipher", live = true))
        assertNull(book.closed("live", "BTCUSDT", "SHORT", -5.0, 2_000_000L))
    }

    @Test fun stateSurvivesARestart() {
        val book = AgentControlBook()
        book.setLossLimit(5.0)
        book.setSwitch("day_atlas", AgentSwitch.OFF)
        book.opened(AgentTicket("Cipher", "live", "SOLUSDT", "LONG", 1_000_000L))
        val copy = AgentControlBook().apply { decode(book.encode()) }
        assertEquals(AgentSwitch.OFF, copy.state("day_atlas").switch)
        assertTrue(copy.closed("live", "SOLUSDT", "LONG", -5.0, 2_000_000L)!!.contains("disabled"))
    }
    @Test fun legacyForwardPermissionMigratesToOffNotLive() {
        val book = AgentControlBook()
        book.decode("""{"agents":{"cipher":{"switch":"FORWARD","dd":5.0,"demoted":false,"rec":0.0}}}""")
        assertEquals(AgentSwitch.OFF, book.state("cipher").switch)
        assertNotNull(book.refusal("cipher", live = true))
    }

}
