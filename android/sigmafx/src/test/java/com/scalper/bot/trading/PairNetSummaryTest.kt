package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PairNetSummaryTest {
    private fun row(symbol: String, gross: Double?, fees: Double?, funding: Double?, net: Double, mode: String = "FORWARD", prov: Boolean = false) =
        ClosedCost(symbol, mode, gross, fees, funding, net, prov)

    @Test fun netIsGrossMinusFeesPlusFundingPerPair() {
        val rows = listOf(
            row("GBPUSDUSDT", 1.00, 0.10, -0.02, 0.88),
            row("GBPUSDUSDT", -0.50, 0.10, 0.01, -0.59),
            row("EURUSDUSDT", 0.30, 0.05, 0.0, 0.25)
        )
        val s = PairNetSummary.summarize(rows)
        val gbp = PairNetSummary.forPair(s, "gbpusdusdt", "forward")!!
        assertEquals(2, gbp.trades); assertEquals(1, gbp.wins)
        assertEquals(0.50, gbp.gross, 1e-9); assertEquals(0.20, gbp.fees, 1e-9); assertEquals(-0.01, gbp.funding, 1e-9)
        assertEquals(0.29, gbp.net, 1e-9)
        assertEquals(gbp.gross - gbp.fees + gbp.funding, gbp.net, 1e-9)
        assertEquals(0.25, PairNetSummary.forPair(s, "EURUSDUSDT", "FORWARD")!!.net, 1e-9)
    }

    @Test fun forwardAndLiveLedgersStaySeparate() {
        val s = PairNetSummary.summarize(listOf(row("GBPUSDUSDT", 1.0, 0.1, 0.0, 0.9, "FORWARD"), row("GBPUSDUSDT", 2.0, 0.2, 0.0, 1.8, "LIVE")))
        assertEquals(2, s.size)
        assertEquals(0.9, PairNetSummary.forPair(s, "GBPUSDUSDT", "FORWARD")!!.net, 1e-9)
        assertEquals(1.8, PairNetSummary.forPair(s, "GBPUSDUSDT", "LIVE")!!.net, 1e-9)
        assertNull(PairNetSummary.forPair(s, "USDJPYUSDT", "LIVE"))
    }

    @Test fun tradesWithoutCostBreakdownAreCountedNotInvented() {
        val s = PairNetSummary.summarize(listOf(row("GBPUSDUSDT", null, null, null, 0.40), row("GBPUSDUSDT", 1.0, 0.1, 0.0, 0.9, prov = true)))
        val p = s.single()
        assertEquals(1, p.unverified); assertEquals(1, p.provisional)
        assertEquals(1.0, p.gross, 1e-9); assertEquals(0.1, p.fees, 1e-9)
        assertEquals(1.30, p.net, 1e-9)
        assertNotNull(p)
    }
}
