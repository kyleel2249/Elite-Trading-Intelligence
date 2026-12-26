package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import org.junit.Assert.assertNull
import org.junit.Test

class ForexRegimeStrategiesTest {
    private fun series(closes: DoubleArray, volumes: DoubleArray = DoubleArray(closes.size) { 100.0 }): Series {
        val n = closes.size
        return Series(LongArray(n) { it * 60_000L }, DoubleArray(n) { if (it == 0) closes[it] else closes[it - 1] },
            DoubleArray(n) { maxOf(closes[it], if (it == 0) closes[it] else closes[it - 1]) + 0.0005 },
            DoubleArray(n) { minOf(closes[it], if (it == 0) closes[it] else closes[it - 1]) - 0.0005 }, closes, volumes)
    }

    @Test fun alternateRegimeStrategiesAreDisabledForDedicatedGbpPairs() {
        val s = series(DoubleArray(160) { 1.25 + it * 0.0002 })
        assertNull(ForexRegimeStrategies.evaluate("GBPUSD", s))
        assertNull(ForexRegimeStrategies.evaluate("GBPUSDT", s))
    }
}
