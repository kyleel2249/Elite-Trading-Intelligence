package com.scalper.bot

import com.scalper.bot.desk.AgentStyle
import com.scalper.bot.desk.DeskCalibration
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskCalibrationTest {
    /** Candles with a constant range of 0.02% of price, about a quiet 5m forex candle. */
    private fun quiet(n: Int = 200) = Series(
        LongArray(n) { it * 300_000L }, DoubleArray(n) { 1.0 }, DoubleArray(n) { 1.0001 }, DoubleArray(n) { 0.9999 },
        DoubleArray(n) { 1.0 }, DoubleArray(n) { 100.0 }
    )

    @Test fun measuresTypicalCandleRange() {
        assertEquals(0.02, DeskCalibration.atrPct(quiet()), 1e-6)
        assertEquals(0.0, DeskCalibration.atrPct(quiet(10)), 0.0)
    }

    @Test fun targetsAlwaysClearCostsAndShrinkToForexSize() {
        for (style in AgentStyle.values()) {
            val r = DeskCalibration.range(style, 0.02, 0.16)
            assertTrue(style.name, r.tp.start >= 0.32 - 1e-9 && r.sl.start >= 0.16 - 1e-9)
            assertTrue(style.name, r.tp.endInclusive > r.tp.start && r.sl.endInclusive > r.sl.start)
        }
        val day = DeskCalibration.range(AgentStyle.TREND_FOLLOWING, 0.02, 0.16)
        assertTrue(day.tp.endInclusive < AgentStyle.TREND_FOLLOWING.range.tp.endInclusive)
    }

    @Test fun unknownVolatilityKeepsTheStyleRange() {
        assertSame(AgentStyle.SMC.range, DeskCalibration.range(AgentStyle.SMC, 0.0, 0.16))
    }

    @Test fun readsTakerFeesAndIgnoresImplausibleOnes() {
        val body = """{"data":[{"symbol":"A","takerFeeRate":"0.0006"},{"symbol":"B","takerFeeRate":"0.5"},{"symbol":"C"}]}"""
        val fees = DeskCalibration.parseTakerFees(body)
        assertEquals(setOf("A"), fees.keys)
        assertEquals(0.06, fees.getValue("A"), 1e-9)
        assertTrue(DeskCalibration.parseTakerFees("not json").isEmpty())
    }
}
