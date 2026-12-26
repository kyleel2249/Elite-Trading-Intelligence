package com.scalper.bot.trading

import com.scalper.bot.data.BookEntry
import com.scalper.bot.data.OrderBook
import com.scalper.bot.desk.Ind
import com.scalper.bot.desk.intel.BarFlow
import com.scalper.bot.desk.intel.FlowBasis
import com.scalper.bot.desk.intel.OrderFlowEngine
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderFlowDataTest {
    private fun book(bid: Double, bidQty: Double, ask: Double, askQty: Double, depth: Int = 5, step: Double = 0.1, rest: Double = 5.0) =
        OrderBook(
            listOf(BookEntry(bid, bidQty)) + (1 until depth).map { BookEntry(bid - it * step, rest) },
            listOf(BookEntry(ask, askQty)) + (1 until depth).map { BookEntry(ask + it * step, rest) }
        )

    // ---------- aggressor classification ----------

    @Test fun exchangeSideWinsThenQuoteRuleThenTickRule() {
        val c = AggressorClassifier()
        assertEquals(1 to AggressorSource.EXCHANGE, c.classify(100.0, 1, 99.9, 100.1))
        assertEquals(-1 to AggressorSource.QUOTE, c.classify(99.9, 0, 99.9, 100.1))
        assertEquals(1 to AggressorSource.QUOTE, c.classify(100.1, 0, 99.9, 100.1))
        assertEquals(1 to AggressorSource.QUOTE, c.classify(100.05, 0, 99.9, 100.1)) // above mid
        // No book: tick rule. Up-tick buyer, down-tick seller, zero-tick repeats the last side.
        assertEquals(1 to AggressorSource.TICK, c.classify(100.2, 0, null, null))
        assertEquals(-1 to AggressorSource.TICK, c.classify(100.0, 0, null, null))
        assertEquals(-1 to AggressorSource.TICK, c.classify(100.0, 0, null, null))
    }

    @Test fun firstSidelessPrintWithoutBookIsUnknown() {
        assertEquals(0 to AggressorSource.UNKNOWN, AggressorClassifier().classify(100.0, 0, null, null))
    }

    // ---------- coverage ----------

    @Test fun streamCoverageBreaksOnGaps() {
        val c = FeedCoverage(maxGapMs = 10_000L)
        c.heard(0L); c.heard(5_000L); c.heard(12_000L)
        assertTrue(c.covers(0L, 12_000L))
        c.heard(40_000L) // 28 s silence
        assertFalse(c.covers(0L, 40_000L))
        assertTrue(c.covers(40_000L, 40_000L))
    }

    @Test fun pollsOnlyExtendCoverageWhenTheyOverlap() {
        val c = FeedCoverage()
        c.polled(1_000L, 2_000L, overlapped = false)
        c.polled(1_900L, 3_000L, overlapped = true)
        assertTrue(c.covers(1_000L, 3_000L))
        c.polled(9_000L, 10_000L, overlapped = false) // missed prints in between
        assertFalse(c.covers(1_000L, 10_000L))
    }

    // ---------- tape: rolling CVD, completeness, classification ----------

    @Test fun tapeRollingCvdOverOneFiveAndFifteenMinutes() {
        val tape = TradeTape()
        var id = 0
        // Minute 0-9: steady buying, then 1 minute of selling. Stream keeps the feed covered.
        for (sec in 0 until 660) {
            val now = sec * 1_000L
            val buy = sec < 600
            tape.push(listOf(TapePrint("${id++}", now, 100.0, 1.0, buy)), now)
        }
        val r = tape.reading(659_500L)!!
        assertEquals(-60.0, r.cvd1m, 1e-9)
        assertEquals(240.0 - 60.0, r.cvd5m, 1e-9)
        assertEquals(600.0 - 60.0, r.cvd15m, 1e-9)
        assertTrue(r.complete1m && r.complete5m)
        assertFalse("1m selling vs 5m buying is not a clean confirmation", r.cvdConfirms(-1))
        assertFalse(r.cvdConfirms(1))
    }

    @Test fun polledSampleIsNotComplete() {
        val tape = TradeTape()
        tape.add((0 until 30).map { TapePrint("$it", 59_000L + it, 100.0, 1.0, true) }, 60_000L)
        val r = tape.reading(60_000L)!!
        assertFalse(r.complete1m)
        assertTrue(r.cvdConfirms(1)) // slope 1.0 clears the stricter sampled threshold
    }

    @Test fun sidelessPrintsAreClassifiedFromTheBook() {
        val tape = TradeTape()
        val prints = (0 until 25).map { TapePrint("$it", 1_000L + it, if (it % 5 == 0) 99.9 else 100.1, 1.0, false, AggressorSource.UNKNOWN) }
        val fresh = tape.push(prints, 2_000L, 99.9, 100.1)
        assertEquals(20, fresh.count { it.aggressor == 1 })
        assertEquals(5, fresh.count { it.aggressor == -1 })
        val r = tape.reading(2_000L)!!
        assertEquals(0.8, r.buyShare, 1e-9)
        assertEquals(0.0, r.exchangeClassifiedShare, 1e-9)
    }

    // ---------- per-bar flow ----------

    @Test fun recorderServesOnlyFullyCoveredBarsAndAggregatesMultiples() {
        val coverage = FeedCoverage()
        val rec = FlowBarRecorder(60_000L, coverage = coverage)
        for (sec in 30 until 300) {
            coverage.heard(sec * 1_000L)
            rec.add(sec * 1_000L, 100.0, 1.0, if (sec % 4 == 0) -1 else 1, AggressorSource.EXCHANGE)
        }
        val one = rec.barFlow(longArrayOf(0L, 60_000L, 120_000L, 180_000L), 60_000L)
        assertFalse("bar 0 started before coverage", one.covered!![0])
        assertTrue(one.covered!![1] && one.covered!![2] && one.covered!![3])
        assertEquals(45.0, one.buyVolume[1], 1e-9)
        assertEquals(15.0, one.sellVolume[1], 1e-9)
        val three = rec.barFlow(longArrayOf(60_000L), 180_000L)
        assertTrue(three.covered!![0])
        assertEquals(135.0, three.buyVolume[0], 1e-9)
    }

    // ---------- depth changes ----------

    @Test fun ofiIsPositiveWhenBidsBuildAndOffersAreTaken() {
        val d = DepthFlowTracker()
        var t = 0L
        var bidQty = 5.0
        var askQty = 5.0
        repeat(20) {
            d.onBook(book(100.0, bidQty, 100.1, askQty), t)
            bidQty += 1.0; askQty = (askQty - 0.2).coerceAtLeast(0.5)
            t += 500L
        }
        val r = d.reading(t)!!
        assertTrue(r.ofiLong > 0.0)
        assertTrue(r.ofiNormalized >= DepthFlowReading.OFI_PRESSURE)
        assertEquals(1, r.direction)
    }

    @Test fun removedSizeIsSplitIntoTradedAndCancelled() {
        val d = DepthFlowTracker()
        d.onBook(book(100.0, 10.0, 100.1, 10.0), 0L)
        d.onTrade(100.0, 3.0) // 3 traded at the bid
        d.onBook(book(100.0, 2.0, 100.1, 10.0), 500L) // 8 left the bid: 3 traded, 5 pulled
        val r = d.reading(500L, minUpdates = 1)!!
        assertEquals(300.0, r.bidConsumedUsd, 1e-6)
        assertEquals(500.0, r.bidCancelledUsd, 1e-6)
        assertEquals(0.0, r.askCancelledUsd, 1e-9)
    }

    // ---------- measured absorption ----------

    @Test fun bidThatRefillsWhileBeingHitIsMeasuredAbsorption() {
        val m = AbsorptionMeter()
        var t = 0L
        repeat(12) {
            m.onBook(book(100.0, 4.0, 100.1, 4.0), t)
            m.onTrade(t + 100, 100.0, 1.5, -1, 100.0, 100.1) // sellers hit the 100.0 bid
            t += 1_000L
        }
        val e = m.reading(t)!!
        assertEquals(1, e.side)
        assertEquals(100.0, e.price, 1e-9)
        assertEquals(18.0, e.aggressiveVolume, 1e-9)
        assertTrue(e.refillRatio >= 4.0) // 18 traded into ~4 displayed
        assertEquals(0.0, e.penetrationBps, 1e-9)
    }

    @Test fun levelThatGivesWayIsNotAbsorption() {
        val m = AbsorptionMeter()
        var t = 0L
        repeat(12) {
            m.onBook(book(100.0, 4.0, 100.1, 4.0), t)
            m.onTrade(t + 100, 100.0, 1.5, -1, 100.0, 100.1)
            t += 1_000L
        }
        m.onBook(book(99.8, 4.0, 99.9, 4.0), t) // the offer dropped below the level: it broke
        assertNull(m.reading(t))
    }

    @Test fun thinTradingIsNotAbsorption() {
        val m = AbsorptionMeter()
        m.onBook(book(100.0, 50.0, 100.1, 50.0), 0L)
        repeat(6) { m.onTrade(100L + it, 100.0, 1.0, -1, 100.0, 100.1) } // 6 into 50 displayed
        m.onBook(book(100.0, 50.0, 100.1, 50.0), 500L)
        assertNull(m.reading(1_000L))
    }

    // ---------- engine bases ----------

    private fun series(n: Int): Series {
        val r = java.util.Random(3)
        var p = 100.0
        val c = DoubleArray(n) { p *= 1 + r.nextGaussian() * 0.002; p }
        val o = DoubleArray(n) { if (it == 0) c[0] else c[it - 1] }
        val h = DoubleArray(n) { maxOf(o[it], c[it]) * 1.001 }
        val l = DoubleArray(n) { minOf(o[it], c[it]) * 0.999 }
        return Series(LongArray(n) { it * 60_000L }, o, h, l, c, DoubleArray(n) { 100.0 + r.nextInt(50) })
    }

    @Test fun engineMarksEveryBarsBasisAndKeepsProxyWithoutPrints() {
        val s = series(120)
        val atr = Ind.atr(s, 14)
        val proxy = OrderFlowEngine.compute(s, atr)
        assertTrue(proxy.proxy)
        assertTrue(proxy.realBar.none { it })
        assertTrue((0 until s.size).all { proxy.absorption[it] == 0 || proxy.absorptionBasis[it] == FlowBasis.PROXY })

        val covered = BooleanArray(s.size) { it >= 60 }
        val absorb = IntArray(s.size).also { it[100] = 1 }
        val flow = BarFlow(DoubleArray(s.size) { 60.0 }, DoubleArray(s.size) { 40.0 }, covered, absorb, DoubleArray(s.size) { if (it == 100) 3.0 else 0.0 })
        val real = OrderFlowEngine.compute(s, atr, flow)
        assertTrue(real.proxy) // not every bar is real
        assertTrue(real.realBar[100] && !real.realBar[10])
        assertEquals(20.0, real.delta[100], 1e-9)
        assertTrue(real.realCvd[59].isNaN())
        assertEquals(20.0 * 41, real.realCvd[100], 1e-9)
        assertEquals(1, real.absorption[100])
        assertEquals(FlowBasis.MEASURED, real.absorptionBasis[100])
        assertTrue((0 until 80).all { real.divergence[it] == 0 || real.divergenceBasis[it] == FlowBasis.PROXY })
    }

    @Test fun fullyCoveredLegacyBarFlowStaysReal() {
        val s = series(80)
        val flow = BarFlow(DoubleArray(80) { 1.0 }, DoubleArray(80) { 2.0 })
        val f = OrderFlowEngine.compute(s, Ind.atr(s, 14), flow)
        assertFalse(f.proxy)
        assertEquals(-80.0, f.cvd[79], 1e-9)
    }

    // ---------- hub end to end ----------

    @Test fun hubBuildsMeasuredFlowFromStreamedPrintsAndBooks() {
        val sym = "TESTUSDT"
        var t = 1_000_000L
        repeat(40) {
            OrderFlowHub.onStreamBook(sym, book(100.0, 4.0, 100.1, 4.0), t)
            OrderFlowHub.onStreamTrades(sym, listOf(TapePrint("h$it", t + 50, 100.0, 1.5, false)), t + 50)
            t += 1_000L
        }
        val snap = OrderFlowHub.snapshot(sym, t)
        assertTrue(snap.streaming)
        assertNotNull(snap.tape)
        assertTrue(snap.tape!!.cvd1m < 0.0)
        assertNotNull(snap.absorption)
        assertEquals(1, snap.absorption!!.side)
        assertTrue(snap.summary().contains("absorption bid"))
    }
}
