package com.scalper.bot

import com.scalper.bot.data.BookEntry
import com.scalper.bot.data.OrderBook
import com.scalper.bot.desk.AgentStatus
import com.scalper.bot.desk.AgentStyle
import com.scalper.bot.desk.CostModel
import com.scalper.bot.desk.DeskAgent
import com.scalper.bot.desk.DeskBacktester
import com.scalper.bot.desk.Department
import com.scalper.bot.desk.LabConfig
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.StrategyLaboratory
import com.scalper.bot.desk.StyleParams
import com.scalper.bot.desk.TradingDesk
import com.scalper.bot.desk.intel.DepthGate
import com.scalper.bot.desk.intel.DepthTracker
import com.scalper.bot.desk.intel.Intel
import com.scalper.bot.desk.intel.IntelCache
import com.scalper.bot.desk.intel.PivotFinder
import com.scalper.bot.desk.intel.Resampler
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class InstitutionalTest {
    private val fiveMin = 300_000L

    private class Bars(n: Int, private val barMs: Long) {
        val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n); val v = DoubleArray(n) { 1000.0 }
        fun set(i: Int, open: Double, high: Double, low: Double, close: Double, vol: Double = 1000.0) {
            o[i] = open; h[i] = high; l[i] = low; c[i] = close; v[i] = vol
        }
        fun build() = Series(LongArray(o.size) { it * barMs }, o, h, l, c, v)
    }

    /** Candles that follow [close] with a symmetric wick, opening at the previous close. */
    private fun fromCloses(n: Int, barMs: Long = fiveMin, wick: Double = 0.3, vol: (Int) -> Double = { 1000.0 }, close: (Int) -> Double): Series {
        val b = Bars(n, barMs)
        for (i in 0 until n) {
            val c = close(i)
            val o = if (i == 0) c else b.c[i - 1]
            b.set(i, o, max(o, c) + wick, min(o, c) - wick, c, vol(i))
        }
        return b.build()
    }

    private fun walk(n: Int, seed: Long): Series {
        val r = java.util.Random(seed)
        var p = 100.0
        var drift = 0.0
        val b = Bars(n, fiveMin)
        for (i in 0 until n) {
            if (i % 150 == 0) drift = (r.nextDouble() - 0.5) * 0.0015
            val o = p
            val ret = drift + r.nextGaussian() * 0.0015
            p *= 1 + ret
            val wig = abs(r.nextGaussian()) * 0.0012
            b.set(i, o, max(o, p) * (1 + wig * r.nextDouble()), min(o, p) * (1 - wig * r.nextDouble()), p, 800 + r.nextDouble() * 400 + abs(ret) * 400000)
        }
        return b.build()
    }

    private fun same(a: DoubleArray, b: DoubleArray, cut: Int, name: String) {
        for (i in 0 until cut) {
            val x = a[i]; val y = b[i]
            assertTrue("$name differs at bar $i: $x vs $y", (x.isNaN() && y.isNaN()) || abs(x - y) < 1e-9)
        }
    }

    private fun same(a: IntArray, b: IntArray, cut: Int, name: String) {
        for (i in 0 until cut) assertEquals("$name differs at bar $i", a[i], b[i])
    }

    // ---- structure ----

    @Test fun pivotsAreConfirmedOnlyAfterTheirRightBars() {
        val s = fromCloses(60) { i -> 100.0 + 5.0 * Math.sin(i / 4.0) }
        val k = 3
        val piv = PivotFinder.find(s, k)
        assertTrue(piv.highs.isNotEmpty() && piv.lows.isNotEmpty())
        (piv.highs + piv.lows).forEach { assertEquals(it.index + k, it.confirmedAt) }
    }

    @Test fun structureClassifiesBosThenChoch() {
        val way = listOf(100.0 to 0, 110.0 to 10, 106.0 to 15, 115.0 to 25, 108.0 to 30, 103.0 to 40)
        val s = fromCloses(41, wick = 0.2) { i ->
            var out = 100.0
            for (j in 1 until way.size) if (i <= way[j].second) { val a = way[j - 1]; val b = way[j]; out = a.first + (b.first - a.first) * (i - a.second) / (b.second - a.second).toDouble(); break }
            out
        }
        val st = IntelCache.of(s).micro
        val up = (0 until s.size).firstOrNull { st.event[it] == 1 }
        val down = (0 until s.size).firstOrNull { st.event[it] == -2 }
        assertNotNull(up)
        assertNotNull(down)
        assertTrue(up!! < down!!)
        assertEquals(1, st.trend[down - 1])
        assertEquals(-1, st.trend[down])
    }

    @Test fun fairValueGapIsFormedAndRetestedOnce() {
        val b = Bars(60, fiveMin)
        for (i in 0 until 40) b.set(i, 100.0, 100.6, 99.4, 100.0)
        b.set(40, 100.0, 101.0, 99.0, 100.5)
        b.set(41, 100.5, 106.0, 100.4, 105.8)
        b.set(42, 105.8, 107.0, 103.0, 106.5)
        for (i in 43..44) b.set(i, 106.5, 107.0, 103.6, 106.0)
        b.set(45, 106.0, 106.2, 102.5, 104.0)
        for (i in 46..49) b.set(i, 104.0, 105.0, 103.5, 104.5)
        b.set(50, 104.5, 104.8, 101.5, 104.0)
        for (i in 51 until 60) b.set(i, 104.0, 104.6, 103.5, 104.0)
        val st = IntelCache.of(b.build()).micro
        assertEquals(1, st.fvgFormed[42])
        assertEquals(1, st.fvgRetest[45])
        assertEquals(101.0, st.fvgLo[45], 1e-9)
        assertEquals(103.0, st.fvgHi[45], 1e-9)
        assertEquals(1, (0 until 60).count { st.fvgRetest[it] != 0 })
    }

    // ---- liquidity ----

    private fun equalHighs(sweepClose: Double, sweepHigh: Double): Series {
        val b = Bars(40, fiveMin)
        var prev = 100.0
        for (i in 0 until 35) {
            val c = if (i <= 30) max(100.0, 104.7 - 0.9 * min(abs(i - 10), abs(i - 20))) else 100.0
            b.set(i, prev, c + 0.3, c - 0.3, c)
            prev = c
        }
        b.set(35, 100.0, sweepHigh, 99.8, sweepClose)
        for (i in 36 until 40) b.set(i, sweepClose, 105.9, 99.0, 101.0)
        return b.build()
    }

    @Test fun rejectedWickAboveEqualHighsIsASweep() {
        val lq = IntelCache.of(equalHighs(101.0, 106.0)).liquidity
        assertEquals(-1, lq.sweep[35])
        assertEquals(2, lq.sweepTouches[35])
        assertTrue(lq.sweepDepthAtr[35] > 0.5)
        assertEquals(105.0, lq.sweepLevel[35], 1e-9)
        assertTrue((0 until 35).none { lq.sweep[it] == -1 })
    }

    @Test fun closingThroughEqualHighsIsABreakNotASweep() {
        val lq = IntelCache.of(equalHighs(106.5, 107.0)).liquidity
        assertTrue((0 until 40).all { lq.sweep[it] != -1 })
    }

    @Test fun priorDayHighIsADayLevelPool() {
        val b = Bars(48, 3_600_000L)
        for (i in 0 until 24) { val c = 104.0 + 4.0 * Math.sin(i / 3.0); b.set(i, c, c + 0.5, c - 0.5, c) }
        val top = (0 until 24).maxOf { b.h[it] }
        for (i in 24 until 34) b.set(i, 105.0, 105.6, 104.4, 105.0)
        b.set(34, 105.0, top + 1.0, 104.8, top - 2.0)
        for (i in 35 until 48) b.set(i, top - 2.0, top - 1.5, top - 2.5, top - 2.0)
        val lq = IntelCache.of(b.build()).liquidity
        assertEquals(-1, lq.sweep[34])
        assertTrue(lq.sweepDay[34])
        assertEquals(top, lq.sweepLevel[34], 1e-9)
    }

    // ---- order flow ----

    @Test fun heavyVolumeAbsorbedAtTheLowIsBullishAbsorption() {
        val b = Bars(40, fiveMin)
        for (i in 0 until 30) b.set(i, 100.0, 100.6, 99.4, 100.0, 1000.0 + (i % 3) * 50.0)
        b.set(30, 100.0, 100.2, 99.1, 100.1, 3500.0)
        for (i in 31 until 40) b.set(i, 100.1, 100.7, 99.5, 100.1, 1000.0)
        val f = IntelCache.of(b.build()).flow
        assertTrue(f.proxy)
        assertEquals(1, f.absorption[30])
        assertTrue(f.absorptionScore[30] > 2.0)
    }

    @Test fun newLowOnRisingCumulativeDeltaIsBullishDivergence() {
        val b = Bars(30, fiveMin)
        for (i in 0 until 25) { val o = 100.0 - 0.3 * i; b.set(i, o, o + 0.02, o - 0.32, o - 0.3) }
        val o = b.c[24]
        b.set(25, o, o - 0.02, o - 1.0, o - 0.05)
        for (i in 26 until 30) b.set(i, o, o + 0.5, o - 0.3, o + 0.2)
        val f = IntelCache.of(b.build()).flow
        assertEquals(1, f.divergence[25])
        assertTrue(f.cvd[25] > f.cvd[24])
    }

    // ---- auction ----

    private fun twoDayProfile(): Series {
        val b = Bars(192, 900_000L)
        for (i in 0 until 192) {
            val c = 100.0 + 0.4 * Math.sin(i * 0.5)
            val o = if (i == 0) c else b.c[i - 1]
            b.set(i, o, max(o, c) + 0.1, min(o, c) - 0.1, c, 1000.0)
        }
        b.set(30, 100.0, 102.0, 99.8, 100.0, 60.0)
        b.set(60, 100.0, 100.2, 98.0, 100.0, 60.0)
        b.set(96 + 12, 100.0, 100.2, 98.5, 100.1, 1000.0)
        return b.build()
    }

    @Test fun valueAreaConcentratesAroundTheHighVolumeNode() {
        val a = IntelCache.of(twoDayProfile()).auction
        assertEquals(100.0, a.poc[95], 0.5)
        assertTrue(a.valueLow[95] < a.poc[95] && a.poc[95] < a.valueHigh[95])
        assertTrue(a.valueHigh[95] < 101.5 && a.valueLow[95] > 98.5)
        assertEquals(a.poc[95], a.pdPoc[100], 1e-9)
        assertEquals(100.0, a.localPoc[150], 0.6)
    }

    @Test fun probeBelowPreviousValueThatClosesInsideIsRejected() {
        val a = IntelCache.of(twoDayProfile()).auction
        assertEquals(1, a.rejection[108])
        assertTrue(a.pdValueLow[108] > 98.5)
    }

    // ---- multi timeframe ----

    @Test fun higherTimeframeBarsAreExposedOnlyOnceComplete() {
        val s = walk(100, 3L)
        val r = Resampler.resample(s, 12)
        for (i in 0 until s.size) {
            val expected = if ((i + 1) % 12 == 0) i / 12 else i / 12 - 1
            assertEquals("bar $i", expected, r.completed[i])
        }
        assertEquals(s.o[0], r.htf.o[0], 1e-12)
        assertEquals(s.c[11], r.htf.c[0], 1e-12)
        assertEquals((0..11).maxOf { s.h[it] }, r.htf.h[0], 1e-12)
        assertEquals((0..11).sumOf { s.v[it] }, r.htf.v[0], 1e-6)
    }

    @Test fun everyIntelligenceSeriesIsCausal() {
        val full = walk(2600, 21L)
        val cut = 1900
        val part = Series(full.t.copyOf(cut), full.o.copyOf(cut), full.h.copyOf(cut), full.l.copyOf(cut), full.c.copyOf(cut), full.v.copyOf(cut))
        val a = IntelCache.of(full)
        val b = IntelCache.of(part)
        for ((name, pair) in listOf("micro" to (a.micro to b.micro), "major" to (a.major to b.major))) {
            val x = pair.first; val y = pair.second
            same(x.trend, y.trend, cut, "$name.trend"); same(x.event, y.event, cut, "$name.event"); same(x.displacement, y.displacement, cut, "$name.disp")
            same(x.swingHigh, y.swingHigh, cut, "$name.swingHigh"); same(x.swingLow, y.swingLow, cut, "$name.swingLow")
            same(x.obRetest, y.obRetest, cut, "$name.ob"); same(x.obLo, y.obLo, cut, "$name.obLo"); same(x.obAge, y.obAge, cut, "$name.obAge")
            same(x.fvgFormed, y.fvgFormed, cut, "$name.fvgFormed"); same(x.fvgRetest, y.fvgRetest, cut, "$name.fvg"); same(x.fvgAge, y.fvgAge, cut, "$name.fvgAge")
        }
        val l = a.liquidity; val m = b.liquidity
        same(l.sweep, m.sweep, cut, "sweep"); same(l.sweepDepthAtr, m.sweepDepthAtr, cut, "sweepDepth"); same(l.stopRun, m.stopRun, cut, "stopRun")
        same(l.inducement, m.inducement, cut, "inducement"); same(l.buyPool, m.buyPool, cut, "buyPool"); same(l.sellPool, m.sellPool, cut, "sellPool")
        same(l.voidAbove, m.voidAbove, cut, "voidAbove"); same(l.voidBelow, m.voidBelow, cut, "voidBelow")
        val f = a.flow; val g = b.flow
        same(f.delta, g.delta, cut, "delta"); same(f.cvd, g.cvd, cut, "cvd"); same(f.deltaZ, g.deltaZ, cut, "deltaZ"); same(f.volZ, g.volZ, cut, "volZ")
        same(f.divergence, g.divergence, cut, "divergence"); same(f.absorption, g.absorption, cut, "absorption"); same(f.imbalanceRun, g.imbalanceRun, cut, "run")
        val u = a.auction; val w = b.auction
        same(u.vwap, w.vwap, cut, "vwap"); same(u.vwapZ, w.vwapZ, cut, "vwapZ"); same(u.poc, w.poc, cut, "poc"); same(u.valueHigh, w.valueHigh, cut, "vah")
        same(u.valueLow, w.valueLow, cut, "val"); same(u.hvn, w.hvn, cut, "hvn"); same(u.lvn, w.lvn, cut, "lvn"); same(u.pdPoc, w.pdPoc, cut, "pdPoc")
        same(u.rejection, w.rejection, cut, "rejection"); same(u.acceptance, w.acceptance, cut, "acceptance"); same(u.migration, w.migration, cut, "migration")
        same(u.localPoc, w.localPoc, cut, "localPoc"); same(u.dayBars, w.dayBars, cut, "dayBars")
        same(a.volState, b.volState, cut, "volState"); same(a.session, b.session, cut, "session")
        for (i in 0 until cut) assertEquals("regime at $i", a.regime[i], b.regime[i])
        for ((name, pair) in listOf("h1" to (a.h1 to b.h1), "h4" to (a.h4 to b.h4))) {
            same(pair.first.trend, pair.second.trend, cut, "$name.trend"); same(pair.first.lastEvent, pair.second.lastEvent, cut, "$name.event")
            same(pair.first.buyTarget, pair.second.buyTarget, cut, "$name.buy"); same(pair.first.sellTarget, pair.second.sellTarget, cut, "$name.sell")
            same(pair.first.voidAbove, pair.second.voidAbove, cut, "$name.voidAbove"); same(pair.first.voidBelow, pair.second.voidBelow, cut, "$name.voidBelow")
        }
        assertTrue(a.h1.ready)
    }

    @Test fun intelligenceIsComputedOncePerSeries() {
        val s = walk(300, 4L)
        assertTrue(IntelCache.of(s) === IntelCache.of(s))
    }

    // ---- depth ----

    private fun book(bidQty: Double, askQty: Double, gapBps: Double = 2.0, wallAsk: Double = 0.0): OrderBook {
        val bestBid = 100.0
        val bestAsk = bestBid * (1 + gapBps / 10_000.0)
        val bids = (0 until 10).map { BookEntry(bestBid - it * 0.01, bidQty) }
        val asks = (0 until 10).map { BookEntry(bestAsk + it * 0.01, if (wallAsk > 0.0 && it == 3) wallAsk else askQty) }
        return OrderBook(bids, asks)
    }

    @Test fun persistentBidDepthGivesALongImbalance() {
        val t = DepthTracker()
        var d = t.update(book(3.0, 1.0))
        repeat(4) { d = t.update(book(3.0, 1.0)) }
        assertEquals(1, d.direction)
        assertTrue(d.imbalance > 0.4)
        assertFalse(d.spoofSuspected)
    }

    @Test fun wallsThatVanishBeforeTradingAreDiscountedAndFlagged() {
        val t = DepthTracker()
        t.update(book(1.0, 1.0))
        val withWall = t.update(book(1.0, 1.0, wallAsk = 200.0))
        assertTrue(abs(withWall.rawImbalance) > 0.5)
        assertTrue(abs(withWall.imbalance) < 0.1)
        t.update(book(1.0, 1.0))
        t.update(book(1.0, 1.0, wallAsk = 200.0))
        val after = t.update(book(1.0, 1.0))
        assertTrue(after.spoofSuspected)
    }

    @Test fun gateVetoesScalpersButOnlyAdjustsDayTraders() {
        val wide = DepthTracker().update(book(1.0, 1.0, gapBps = 20.0))
        assertFalse(DepthGate.judge(1, wide, true).allowed)
        assertTrue(DepthGate.judge(1, wide, false).allowed)
        val t = DepthTracker()
        var heavyAsk = t.update(book(1.0, 3.0))
        repeat(4) { heavyAsk = t.update(book(1.0, 3.0)) }
        assertFalse(DepthGate.judge(1, heavyAsk, true).allowed)
        val soft = DepthGate.judge(1, heavyAsk, false)
        assertTrue(soft.allowed)
        assertTrue(soft.confidenceDelta < 0)
        assertTrue(DepthGate.judge(-1, heavyAsk, true).confidenceDelta > 0)
    }

    @Test fun deskAppliesTheDepthGateToScalpersOnly() {
        val s = fromCloses(260, wick = 0.1, vol = { i -> if (i >= 250) 3000.0 else 1000.0 }) { i ->
            if (i < 248) 100.0 + 0.05 * Math.sin(i * 1.3) else 100.0 + (i - 247) * 0.6
        }
        val scalper = DeskAgent("scalp_momentum", AgentStyle.MOMENTUM_SCALP, StyleParams(3, 20, 1.0, 0.3, 0.5, 15), AgentStatus.ACTIVE, 0L)
        val day = DeskAgent("day_breakout", AgentStyle.BREAKOUT, StyleParams(8, 30, 1.0, 0.8, 1.6, 60), AgentStatus.ACTIVE, 0L)
        val open = TradingDesk(listOf(scalper, day)).scan("X", s, 1L)
        assertTrue("fixture must make the scalper fire: ${open.muted} ${open.regime.regime}", open.signals.any { it.agentId == "scalp_momentum" })
        val wide = DepthTracker().update(book(1.0, 1.0, gapBps = 25.0))
        val gated = TradingDesk(listOf(scalper, day)).scan("X", s, 1L, wide)
        assertTrue(gated.signals.none { it.agentId == "scalp_momentum" })
        assertTrue(gated.muted.any { it.startsWith("scalp_momentum") && it.contains("depth gate") })
        assertEquals(open.signals.any { it.agentId == "day_breakout" }, gated.signals.any { it.agentId == "day_breakout" })
    }

    // ---- departments ----

    @Test fun fiveInstitutionalScalpersAndFiveInstitutionalDayTradersAreRegistered() {
        val inst = AgentStyle.values().filter { it.name.startsWith("INST_") }
        assertEquals(5, inst.count { it.department == Department.SCALPING })
        assertEquals(5, inst.count { it.department == Department.DAY_TRADING })
        inst.forEach { assertFalse(it.suited.contains(MarketRegime.LOW_LIQUIDITY)) }
    }

    // ---- laboratory ----

    private val every100 = { i: Int -> if (i % 100 == 0) 1 else 0 }
    private val holdTen = StyleParams(3, 10, 0.0, 50.0, 50.0, 120)

    @Test fun feesAreChargedExactlyPerSide() {
        val s = walk(1500, 8L)
        val a = DeskBacktester.run(s, every100, holdTen, costs = CostModel(feePctPerSide = 0.06))
        val b = DeskBacktester.run(s, every100, holdTen, costs = CostModel(feePctPerSide = 0.12))
        assertTrue(a.trades > 5)
        assertEquals(a.trades, b.trades)
        assertEquals(a.netPct - a.trades * 0.12, b.netPct, 1e-9)
    }

    @Test fun fundingIsChargedForEveryEightHourBoundaryCrossed() {
        val s = walk(1500, 8L)
        val base = DeskBacktester.run(s, every100, holdTen, costs = CostModel())
        val funded = DeskBacktester.run(s, every100, holdTen, costs = CostModel(fundingPctPer8h = 0.01))
        var crossings = 0L
        funded.records.forEach { crossings += Math.floorDiv(s.t[it.exitIdx], CostModel.FUNDING_MS) - Math.floorDiv(s.t[it.entryIdx], CostModel.FUNDING_MS) }
        assertTrue(crossings > 0)
        assertEquals(base.netPct - crossings * 0.01, funded.netPct, 1e-9)
    }

    @Test fun signedFundingPaysShortsAndChargesLongs() {
        val s = walk(1500, 8L)
        val shortEvery = { i: Int -> if (i % 100 == 0) -1 else 0 }
        val plain = DeskBacktester.run(s, shortEvery, holdTen, costs = CostModel())
        val signed = DeskBacktester.run(s, shortEvery, holdTen, costs = CostModel(fundingPctPer8h = 0.01, signedFunding = true))
        assertTrue(signed.netPct > plain.netPct)
    }

    @Test fun latencyMakesEntriesWorse() {
        val s = walk(1500, 8L)
        val fast = DeskBacktester.run(s, every100, holdTen, costs = CostModel())
        val slow = DeskBacktester.run(s, every100, holdTen, costs = CostModel(latencyMs = 1500L))
        assertEquals(fast.trades, slow.trades)
        assertTrue(slow.netPct < fast.netPct)
    }

    @Test fun stressScenariosStartFromBaseAndCombineEveryCost() {
        val base = CostModel()
        val sc = StrategyLaboratory.scenarios(base)
        assertEquals(4, sc.size)
        assertEquals(base, sc.first().second)
        val all = sc.last().second
        // The retired 2x-fee multiplier must not return; stress combines funding, latency and slippage.
        assertEquals(base.feePctPerSide, all.feePctPerSide, 1e-12)
        assertTrue(all.fundingPctPer8h > 0.0 && all.latencyMs > 0L && all.slippagePct > base.slippagePct)
    }

    @Test fun laboratoryReportsEveryStrategySeparately() {
        val s = walk(3000, 5L)
        val reports = StrategyLaboratory.testAll(s, 7L)
        assertEquals(AgentStyle.values().size, reports.size)
        assertEquals(AgentStyle.values().toList(), reports.map { it.style })
        reports.forEach { r ->
            val sealed = r.research.sealed
            if (sealed != null) assertEquals(sealed.trades, r.byRegime.sumOf { it.trades })
            if (!r.research.promoted) assertTrue(r.scenarios.isEmpty() && !r.survivesStress)
        }
    }

    @Test fun promotedStrategyIsStressedOnTheSealedSlice() {
        val s = walk(3000, 5L)
        val loose = LabConfig(candidates = 24, minDesignTrades = 5, minSealedTrades = 1, minSealedPf = 0.0, minRetention = 0.0)
        val promoted = StrategyLaboratory.testAll(s, 7L, loose).filter { it.research.promoted }
        assertTrue("loosened lab should promote at least one style", promoted.isNotEmpty())
        promoted.forEach { r ->
            assertEquals(4, r.scenarios.size)
            assertEquals(r.research.sealed, r.scenarios.first().result)
            assertEquals(r.scenarios.last().result.netPct > 0.0 && r.scenarios.last().result.profitFactor >= 1.0 && r.scenarios.last().result.trades > 0, r.survivesStress)
        }
    }
}
