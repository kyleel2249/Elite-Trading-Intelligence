package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class IctFibonacciConfluenceTest {
    private fun candles(): Series {
        val n = 180
        val close = DoubleArray(n) { 1.10 + it * 0.0002 + sin(it / 5.0) * 0.004 }
        return Series(
            LongArray(n) { it * 900_000L },
            DoubleArray(n) { if (it == 0) close[it] else close[it - 1] },
            DoubleArray(n) { maxOf(close[it], if (it == 0) close[it] else close[it - 1]) + 0.001 },
            DoubleArray(n) { minOf(close[it], if (it == 0) close[it] else close[it - 1]) - 0.001 },
            close,
            DoubleArray(n) { 100.0 }
        )
    }

    @Test fun confluenceScoreIsBoundedAndDirectionPreserved() {
        val long = IctFibonacciConfluence.evaluate(candles(), 1)
        val short = IctFibonacciConfluence.evaluate(candles(), -1)
        assertEquals(1, long.direction)
        assertEquals(-1, short.direction)
        assertTrue(long.score in 0..100)
        assertTrue(short.score in 0..100)
    }

    @Test fun insufficientHistoryIsAdvisoryAndNeverFabricatesScore() {
        val s = Series(
            longArrayOf(0, 900_000), doubleArrayOf(1.0, 1.0), doubleArrayOf(1.1, 1.1),
            doubleArrayOf(0.9, 0.9), doubleArrayOf(1.0, 1.0), doubleArrayOf(1.0, 1.0)
        )
        val result = IctFibonacciConfluence.evaluate(s, 1)
        assertEquals(0, result.score)
        assertEquals("insufficient_closed_candles", result.note)
    }
}
