package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class ProofAndRiskTest {
    private fun trade(i: Int, net: Double, live: Boolean = false, tags: List<String> = listOf("vwap")) =
        DeptTrade(1_000L + i, TradingDept.DAY, "BTCUSDT", live, net, tags, "London")

    private fun judge(t: List<DeptTrade>) = PromotionGate.judge(t, TradingDept.DAY, "BTCUSDT")

    @Test
    fun pairIsPromotedOnlyAfterEnoughProfitableValidationTrades() {
        assertFalse(judge(List(19) { trade(it, 0.5) }).promoted)
        assertTrue(judge(List(20) { trade(it, 0.5) }).promoted)
        assertFalse(judge(List(30) { trade(it, -0.1) }).promoted)
        assertFalse(judge(List(30) { trade(it, 0.5) } + List(10) { trade(100 + it, -0.2) }).promoted)
    }

    @Test
    fun losingLiveRunDemotesUntilFreshValidationEvidence() {
        val demoted = List(25) { trade(it, 0.5) } + List(8) { trade(100 + it, -0.3, live = true) }
        assertFalse(judge(demoted).promoted)
        assertTrue(judge(demoted + List(20) { trade(200 + it, 0.5) }).promoted)
    }

    @Test
    fun noDepartmentSkipsPromotion() {
        // One standard: no department or pair may skip promotion.
        assertNotNull(PromotionGate.liveRefusal(emptyList(), TradingDept.DAY, "BTCUSDT", false))
        assertNotNull(PromotionGate.liveRefusal(emptyList(), TradingDept.DAY, "BTCUSDT", true))
        assertNotNull(PromotionGate.liveRefusal(List(8) { trade(it, -0.3, live = true) }, TradingDept.DAY, "BTCUSDT", false))
    }

    @Test
    fun losingInputsArePaused() {
        val t = List(30) { trade(it, -0.4, tags = listOf("vwap", "htf_bias")) }
        assertEquals(setOf("vwap"), TagScorecard.paused(t, TradingDept.DAY, 2_000L))
        assertTrue(TagScorecard.paused(t.take(10), TradingDept.DAY, 2_000L).isEmpty())
    }

    @Test
    fun tradeAndStrategyIdRoundTrip() {
        val t = trade(1, 0.25, tags = listOf("bos", "vwap"))
        assertEquals(t, DeptTradeCodec.decode(DeptTradeCodec.encode(t)))
        assertNull(DeptTradeCodec.decode("junk"))
        val id = DeptTradeCodec.strategyId(TradingDept.DAY, "day_atlas", t.tags)
        assertEquals(TradingDept.DAY to t.tags, DeptTradeCodec.parseStrategyId(id))
        assertEquals(TradingDept.DAY to t.tags, DeptTradeCodec.parseStrategyId("PURE:day_day_atlas_bos+vwap"))
        assertNull(DeptTradeCodec.parseStrategyId("strat-7"))
    }

    @Test
    fun requestedCapitalIsIndependentOfStopDistance() {
        assertEquals(10.0, VolatilitySizing.capital(10.0, 1.0), 1e-9)
        assertEquals(10.0, VolatilitySizing.capital(10.0, 0.2), 1e-9)
        assertEquals(10.0, VolatilitySizing.capital(10.0, 0.2, 2.0), 1e-9)
        assertEquals(1.0, VolatilitySizing.capital(1.0, 2.0), 1e-9)
    }

    @Test
    fun correlationRemainsAnalyticalWithoutAnApplicationNotionalCeiling() {
        val open = listOf(Exposure("EURUSDUSDT", "LONG", 800.0))
        // Long GBP/USD is also short USD; short USD/JPY too. Long USD/JPY is the opposite USD bet.
        val sameUsdBet = Exposure("GBPUSDUSDT", "LONG", 500.0)
        val sameUsdBet2 = Exposure("USDJPYUSDT", "SHORT", 500.0)
        val oppositeUsdBet = Exposure("GBPUSDUSDT", "SHORT", 500.0)
        assertTrue(CorrelationGuard.linked(open.first(), sameUsdBet, emptyMap()))
        assertTrue(CorrelationGuard.linked(open.first(), sameUsdBet2, emptyMap()))
        assertFalse(CorrelationGuard.linked(open.first(), oppositeUsdBet, emptyMap()))
        assertNull(CorrelationGuard.refusal(open, sameUsdBet, emptyMap(), 1000.0))
        assertNull(CorrelationGuard.refusal(open, sameUsdBet2, emptyMap(), 1000.0))
        val a = DoubleArray(50) { Math.sin(it.toDouble()) }
        assertEquals(1.0, CorrelationGuard.correlation(a, a)!!, 1e-9)
    }

    @Test
    fun fundingNewsAndPartialRules() {
        assertNotNull(FundingFilter.refusal("LONG", 0.001))
        assertNull(FundingFilter.refusal("SHORT", 0.001))
        val e = NewsBlackout.parse("2026-12-10 13:30 US CPI\nbad line\n2026-99-99 10:00 x")
        assertEquals(1, e.size)
        assertNotNull(NewsBlackout.active(e, 0L, e[0].atMs - 60_000L))
        assertNull(NewsBlackout.active(e, 0L, e[0].atMs + 3_600_000L))
        assertTrue(PartialExit.due(0.5, 0.5, false, 10.0))
        assertFalse(PartialExit.due(0.5, 0.5, true, 10.0))
    }

    @Test
    fun backtestsProduceCostedTradesWithoutLookingAhead() {
        var total = 0
        for (seed in 1L..4L) {
            val r = Random(seed)
            var price = 100.0
            val n = 900
            val t = LongArray(n); val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n); val v = DoubleArray(n)
            for (i in 0 until n) {
                t[i] = 1_700_000_040_000L / 60_000L * 60_000L + i * 60_000L
                o[i] = price; price *= 1.0 + 0.0004 + r.nextGaussian() * 0.003; c[i] = price
                h[i] = maxOf(o[i], c[i]) * (1 + Math.abs(r.nextGaussian()) * 0.002)
                l[i] = minOf(o[i], c[i]) * (1 - Math.abs(r.nextGaussian()) * 0.002)
                v[i] = 100 + Math.abs(r.nextGaussian()) * 200
            }
            val s = Series(t, o, h, l, c, v)
            val full = DeptBacktester.run(TradingDept.SCALPING, "BTCUSDT", s, false)
            val half = DeptBacktester.run(TradingDept.SCALPING, "BTCUSDT", s.slice(0, 700), false)
            assertEquals(half.trades, full.trades.take(half.trades.size))
            assertTrue(full.trades.all { it.netPct.isFinite() })
            total += full.trades.size
        }
        assertTrue("expected backtest trades", total > 0)
    }
}
