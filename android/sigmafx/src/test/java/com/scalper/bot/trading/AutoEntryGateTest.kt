package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AutoEntryGateTest {
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun everyWeekdayHourIsAnEntrySessionAndTheWeekendIsNot() {
        // London is open at 10:00Z; the one instrument is allowed, every other contract is refused at the same moment.
        assertNull(ForexAutoTradePolicy.entryRefusal("GBPUSDUSDT", at("2026-12-10T10:00:00Z")))
        assertNotNull(ForexAutoTradePolicy.entryRefusal("GBPUSDT", at("2026-12-10T10:00:00Z")))
        for (other in listOf("EURUSDUSDT", "USDJPYUSDT", "XAUTUSDT", "BTCUSDT")) {
            assertNotNull(other, ForexAutoTradePolicy.entryRefusal(other, at("2026-12-10T10:00:00Z")))
        }
        // Sydney/Tokyo hours, the New York close and the Sunday open are all entry windows.
        for (t in listOf("2026-12-10T03:00:00Z", "2026-12-10T23:00:00Z", "2026-12-10T22:00:00Z", "2026-12-13T22:00:00Z")) {
            assertNull(t, ForexAutoTradePolicy.entryRefusal("GBPUSDUSDT", at(t)))
        }
        // Friday 17:00 New York to Sunday 17:00 New York stays closed.
        for (t in listOf("2026-12-11T22:00:00Z", "2026-12-12T10:00:00Z", "2026-12-13T21:59:00Z")) {
            assertNotNull(t, ForexAutoTradePolicy.entryRefusal("GBPUSDUSDT", at(t)))
        }
    }

    @Test fun nextWindowUsesTheNextActiveSessionAfterTheWeekend() {
        // Saturday: the next session is the Sunday Asia-Pacific open.
        assertEquals(at("2026-12-13T22:00:00Z"), ForexAutoTradePolicy.nextWindow(at("2026-12-12T10:00:00Z")))
        assertEquals(at("2026-12-10T10:00:00Z"), ForexAutoTradePolicy.nextWindow(at("2026-12-10T10:00:00Z")))
    }

    @Test fun currencyExposureCountsSharedLegs() {
        val open = listOf("EURUSDUSDT" to "LONG", "GBPUSDUSDT" to "LONG")
        assertEquals(-2, CurrencyExposure.net(open)["USD"])
        // Currency concentration remains visible in analysis but no longer blocks order admission.
        assertNull(CurrencyExposure.refusal(open, "AUDUSD", "LONG", 2))
        assertNull(CurrencyExposure.refusal(open, "AUDUSD", "SHORT", 2))
        assertNull(CurrencyExposure.refusal(open, "AUDUSD", "LONG", 0))
    }
}
