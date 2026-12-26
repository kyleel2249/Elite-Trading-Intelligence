package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetProfitTpslTest {
    private fun at(side: String, pct: Double) = NetProfitTpsl.price(side, 100.0, pct)

    @Test fun noStopUntilThePriceIsFarEnoughIntoProfit() {
        for (side in listOf("LONG", "SHORT")) {
            assertNull(NetProfitTpsl.stop(side, 100.0, at(side, -1.0), null, null))
            assertNull(NetProfitTpsl.stop(side, 100.0, at(side, 0.30), null, null))
            val stop = NetProfitTpsl.stop(side, 100.0, at(side, 0.40), null, null)!!
            assertTrue(NetProfitTpsl.pct(side, 100.0, stop) >= NetProfitTpsl.MIN_STOP_PCT - 1e-9)
            assertTrue(EntryStopPolicy.isProfitLock(side, 100.0, stop))
        }
    }

    @Test fun theAutomaticStopFollowsAndNeverLoosens() {
        for (side in listOf("LONG", "SHORT")) {
            val first = NetProfitTpsl.stop(side, 100.0, at(side, 0.40), null, null)!!
            val higher = NetProfitTpsl.stop(side, 100.0, at(side, 1.0), first, null)!!
            assertEquals(0.5, NetProfitTpsl.pct(side, 100.0, higher), 1e-9)
            assertEquals(higher, NetProfitTpsl.stop(side, 100.0, at(side, 0.55), higher, null)!!, 1e-9)
            assertTrue(NetProfitTpsl.hit(side, at(side, 0.45), higher))
        }
    }

    @Test fun aChosenStopWaitsUntilThePriceIsPastIt() {
        val chosen = at("LONG", 0.6)
        assertNull(NetProfitTpsl.stop("LONG", 100.0, at("LONG", 0.5), null, chosen))
        assertEquals(chosen, NetProfitTpsl.stop("LONG", 100.0, at("LONG", 0.7), null, chosen)!!, 1e-9)
    }

    @Test fun pricesThatWouldNotMakeANetProfitAreRefused() {
        assertNotNull(NetProfitTpsl.refusal("LONG", 100.0, 100.0, null, 99.0, 101.0))
        assertNotNull(NetProfitTpsl.refusal("LONG", 100.0, 100.0, null, 100.1, 101.0))
        assertNotNull(NetProfitTpsl.refusal("LONG", 100.0, 100.0, 100.1, null, null))
        assertNotNull(NetProfitTpsl.refusal("SHORT", 100.0, 100.0, null, 101.0, 99.0))
        assertNotNull(NetProfitTpsl.refusal("LONG", 100.0, 100.0, 100.5, 100.6, null))
        assertNotNull(NetProfitTpsl.refusal("LONG", 100.0, 101.0, 100.5, null, null))
        assertNull(NetProfitTpsl.refusal("LONG", 100.0, 100.0, 101.0, 100.5, null))
        assertNull(NetProfitTpsl.refusal("SHORT", 100.0, 100.0, 99.0, 99.5, null))
    }

    @Test fun anExistingProfitableTakeProfitIsLeftAlone() {
        assertNull(NetProfitTpsl.takeProfitToPlace("LONG", 100.0, 100.0, 100.45, null, null, 0.45))
        assertEquals(at("LONG", 0.45), NetProfitTpsl.takeProfitToPlace("LONG", 100.0, 100.0, null, null, null, 0.45)!!, 1e-9)
        // A target inside the cost band is lifted into net profit.
        assertEquals(at("LONG", NetProfitTpsl.MIN_TP_PCT), NetProfitTpsl.takeProfitToPlace("LONG", 100.0, 100.0, 100.1, null, null, 0.1)!!, 1e-9)
        assertEquals(101.0, NetProfitTpsl.takeProfitToPlace("LONG", 100.0, 100.0, 100.45, null, 101.0, 0.45)!!, 1e-9)
        assertNull(NetProfitTpsl.takeProfitToPlace("LONG", 100.0, 100.0, 100.45, 101.0, 101.0, 0.45))
    }

    @Test fun theChoiceSurvivesARestart() {
        val m = ManagedPosition(
            com.scalper.bot.engine.ActiveScalpPosition("1", "GBPUSDUSDT", "Bitget", "LONG", "bot", 10.0, 1.25, 1.25, 1.20, 1.30, 0.0),
            0.45, 0.20, null, 20, profitStopPrice = 1.254, wantedStopPrice = 1.255
        )
        val back = AutoTradeSnapshot.fromJson(
            AutoTradeSnapshot(false, AutoConfig(), null, null, null, null, null, positions = listOf(m)).toJson()
        )!!.restoredPositions().single()
        assertEquals(1.254, back.profitStopPrice!!, 1e-9)
        assertEquals(1.255, back.wantedStopPrice!!, 1e-9)
    }
}
