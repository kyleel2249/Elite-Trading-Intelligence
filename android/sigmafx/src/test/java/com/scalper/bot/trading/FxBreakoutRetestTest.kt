package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same scenarios are asserted for the server engine in backend/test/fx-break-retest.test.js. */
class FxBreakoutRetestTest {
    private val m15 = 900_000L
    private val h1 = 3_600_000L
    private val start = 300L * h1

    private fun series(rows: List<DoubleArray>, from: Long, step: Long) = Series(
        LongArray(rows.size) { from + it * step },
        DoubleArray(rows.size) { rows[it][0] }, DoubleArray(rows.size) { rows[it][1] },
        DoubleArray(rows.size) { rows[it][2] }, DoubleArray(rows.size) { rows[it][3] }, DoubleArray(rows.size) { 100.0 }
    )

    /** Mirrors a price around 200 to turn a long scenario into the short one. */
    private fun flip(r: DoubleArray) = doubleArrayOf(200 - r[0], 200 - r[2], 200 - r[1], 200 - r[3])

    private fun hourly(dir: Int): Series = series((0 until 300).map {
        val p = 40.0 + it * 0.2
        val row = doubleArrayOf(p, p + 0.3, p - 0.3, p + 0.1)
        if (dir > 0) row else flip(row)
    }, 0L, h1)

    /** 20 quiet bars, a 12-bar impulse, a 12-bar zone [105.6, 106.4], then [tail]. */
    private fun bars(dir: Int, vararg tail: DoubleArray): Series {
        val rows = ArrayList<DoubleArray>()
        repeat(20) { rows += doubleArrayOf(100.0, 100.3, 99.7, 100.0) }
        repeat(12) { val o = 100.0 + it * 0.5; rows += doubleArrayOf(o, o + 0.6, o - 0.1, o + 0.5) }
        repeat(12) { rows += doubleArrayOf(106.0, 106.4, 105.6, 106.0) }
        rows += tail
        return series(if (dir > 0) rows else rows.map { flip(it) }, start, m15)
    }

    private val breakout = doubleArrayOf(106.1, 107.3, 106.0, 107.2)
    private val drift = doubleArrayOf(107.2, 107.3, 106.8, 106.9)
    private val rejection = doubleArrayOf(106.7, 107.1, 106.3, 107.0)

    @Test fun onlyTheGbpUsdPerpetualAgentIsRegistered() {
        assertEquals(listOf("GBPUSD"), RetestAgent.values().map { it.symbol })
        assertEquals(listOf("GBPUSDUSDT"), RetestAgent.values().map { it.contract })
        assertTrue(RetestAgent.values().all { com.scalper.bot.data.ForexMarketUniverse.isBitgetForexPerpetual(it.contract) })
        assertEquals(listOf<String?>(null), RetestAgent.values().map { it.fxPair })
        assertTrue(RetestAgent.values().all { it.ordersContract && !it.isCross })
    }

    @Test fun longEntersOnlyAfterBreakoutRetestAndRejection() {
        val waiting = FxBreakoutRetest.evaluate(bars(1, breakout), hourly(1))
        assertNull(waiting.signal)
        assertEquals("WAIT_RETEST", waiting.phase)
        val s = FxBreakoutRetest.evaluate(bars(1, breakout, drift, rejection), hourly(1)).signal
        assertNotNull(s)
        assertEquals("LONG", s!!.side)
        assertTrue(s.stop < s.zone.high && s.target > s.entry)
        assertEquals(1.5, s.tpPercent / s.slPercent, 1e-6)
    }

    @Test fun androidDefaultsMatchTheLessBrittleServerRetestCalibration() {
        val p = RetestParams()
        assertEquals(1.5, p.minImpulseAtr, 1e-9)
        assertEquals(3.5, p.maxZoneAtr, 1e-9)
        assertEquals(0.05, p.breakoutBufferAtr, 1e-9)
        assertEquals(0.4, p.minBreakoutBodyRatio, 1e-9)
        assertEquals(0.5, p.maxRetestPenetration, 1e-9)
        assertEquals(0.35, p.retestToleranceAtr, 1e-9)
        assertEquals(0.25, p.minRejectionWick, 1e-9)
        assertEquals(32, p.maxWaitBars)
        assertEquals(1.5, p.rewardRisk, 1e-9)
    }

    @Test fun shortMirrorsLong() {
        val s = FxBreakoutRetest.evaluate(bars(-1, breakout, drift, rejection), hourly(-1)).signal
        assertEquals("SHORT", s!!.side)
        assertTrue(s.stop > s.zone.low && s.target < s.entry)
    }

    @Test fun wickBeyondZoneIsNotABreakout() {
        val d = FxBreakoutRetest.evaluate(bars(1, doubleArrayOf(106.1, 108.0, 106.0, 106.2)), hourly(1))
        assertEquals("no_confirmed_breakout", d.note)
    }

    @Test fun deepReturnIntoRangeInvalidates() {
        val deep = doubleArrayOf(107.2, 107.2, 105.8, 106.9)
        val d = FxBreakoutRetest.evaluate(bars(1, breakout, deep), hourly(1))
        assertNull(d.signal)
        assertEquals("retest_penetrated_too_deep_into_original_range", d.note)
    }

    @Test fun hourlyTrendMustAgree() {
        assertNull(FxBreakoutRetest.evaluate(bars(1, breakout, drift, rejection), hourly(-1)).signal)
    }

    @Test fun anOldTriggerIsNotReEntered() {
        val d = FxBreakoutRetest.evaluate(bars(1, breakout, drift, rejection, drift), hourly(1))
        assertNull(d.signal)
    }

    @Test fun crossSeriesDividesAndMultipliesByTime() {
        val gold = series(listOf(doubleArrayOf(4000.0, 4010.0, 3990.0, 4004.0)), start, m15)
        val fx = series(listOf(doubleArrayOf(2.0, 2.0, 2.0, 2.0)), start, m15)
        assertEquals(2002.0, FxBreakoutRetest.cross(gold, fx, CrossOp.DIVIDE).c[0], 1e-9)
        assertEquals(8008.0, FxBreakoutRetest.cross(gold, fx, CrossOp.MULTIPLY).c[0], 1e-9)
        assertEquals(0, FxBreakoutRetest.cross(gold, series(listOf(doubleArrayOf(1.0, 1.0, 1.0, 1.0)), start + m15, m15), CrossOp.DIVIDE).size)
    }
}
