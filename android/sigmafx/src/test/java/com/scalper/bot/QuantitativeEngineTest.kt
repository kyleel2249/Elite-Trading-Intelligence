package com.scalper.bot

import com.scalper.bot.engine.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuantitativeEngineTest {
    private fun candle(index: Int, high: Float = 102f, low: Float = 98f, close: Float = 100f) = CandleAnalysis(
        time = "00:" + index.toString().padStart(2, '0'),
        open = close - 0.2f,
        high = high,
        low = low,
        close = close,
        volume = 100f,
        ema20 = 99f,
        ema50 = 98f,
        vwap = 99f,
        bbUpper = 103f,
        bbLower = 97f,
        rsi = 50f,
        stochRsiK = 50f,
        macdHist = 0.2f,
        obv = index * 100f,
        atr = 2f,
        rvol = 1.8f
    )

    private val intel = LiquidityIntelSnapshot(
        orderBookImbalancePct = 25f,
        fundingRatePct = 0.01f,
        crossExchangeDelta = "Basis +0.100% vs index",
        smtDivergenceStatus = "BULLISH",
        mtfAlignment = "BULLISH",
        sessionBandForecast = "ATR band",
        correlationScore = 0.85f
    )

    @Test fun candleGetsItsOwnIndicatorAndStructureEvidence() {
        val candles = listOf(
            candle(0, high = 101f, low = 99f, close = 100f),
            candle(1, high = 102f, low = 100f, close = 101f),
            candle(2, high = 105f, low = 103f, close = 104f),
            candle(3, high = 106f, low = 103f, close = 105f),
            candle(4, high = 107f, low = 104f, close = 106f),
            candle(5, high = 108f, low = 105f, close = 107f)
        )
        val modules = setOf(
            StrategyModule.FVG, StrategyModule.BOS, StrategyModule.EMA_20_50,
            StrategyModule.VWAP, StrategyModule.MACD, StrategyModule.RELATIVE_VOLUME
        )
        val result = QuantitativeEngine.processMarketData(candles, setOf(EngineSuite.LIQUIDITY_FVG, EngineSuite.SMC_PRO), modules, intel)
        val tagged = result.analyzedCandles[2].strategyTags
        assertTrue(tagged.contains("FVG+"))
        assertTrue(tagged.contains("BOS+"))
        assertTrue(tagged.contains("EMA BULL"))
        assertTrue(tagged.contains("VWAP+"))
        assertTrue(tagged.contains("MACD+"))
        assertTrue(tagged.contains("RVOL 1.8x"))
    }

    @Test fun pointInTimeMarketIntelIsNotBackfilledOntoHistoricalCandles() {
        val candles = (0..5).map { candle(it, high = 102f + it, low = 98f + it, close = 100f + it) }
        val result = QuantitativeEngine.processMarketData(
            candles,
            setOf(EngineSuite.LIQ_INTEL),
            setOf(StrategyModule.ORDERBOOK_IMBALANCE, StrategyModule.FUNDING_RATE, StrategyModule.MTF_CONFLUENCE),
            intel
        )
        assertFalse(result.analyzedCandles[2].strategyTags.any { it.startsWith("BOOK ") })
        assertTrue(result.analyzedCandles.last().strategyTags.any { it.startsWith("BOOK ") })
        assertTrue(result.analyzedCandles.last().strategyTags.any { it.startsWith("FUNDING ") })
        assertTrue(result.analyzedCandles.last().strategyTags.any { it.startsWith("MTF ") })
    }
}
