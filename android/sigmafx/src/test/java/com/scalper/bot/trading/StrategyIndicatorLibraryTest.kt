package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyIndicatorLibraryTest {
    private fun candles(count: Int = 100, rising: Boolean = true): List<MarketCandle> =
        (0 until count).map { i ->
            val base = if (rising) 100.0 + i * 0.25 else 125.0 - i * 0.25
            MarketCandle(i.toLong(), base, base + 0.4, base - 0.2, base + 0.2, 100.0 + (i % 7) * 4.0)
        }

    @Test fun exposesBroadIndicatorAndStrategyCatalog() {
        assertTrue(StrategyIndicatorLibrary.availableIndicators.size >= 12)
        assertTrue(StrategyIndicatorLibrary.availableFamilies.containsAll(StrategyFamily.values().toList()))
    }

    @Test fun evaluatesIndicatorsAndReturnsExplainableStrategyVotes() {
        val result = StrategyIndicatorLibrary.evaluate(candles(), MarketRegime.TRENDING_UP)
        assertTrue(result.indicators.valid)
        assertTrue(result.indicators.values.containsKey(IndicatorId.RSI_14))
        assertTrue(result.indicators.values.containsKey(IndicatorId.MACD_12_26_9))
        assertTrue(result.indicators.values.containsKey(IndicatorId.ATR_14))
        assertTrue(result.indicators.values.containsKey(IndicatorId.VOLUME_PROFILE_POC))
        assertTrue(result.indicators.values.containsKey(IndicatorId.VOLUME_PROFILE_VAH))
        assertTrue(result.indicators.values.containsKey(IndicatorId.VOLUME_PROFILE_VAL))
        assertTrue(result.indicators.values.containsKey(IndicatorId.PRIOR_DAY_HIGH))
        assertTrue(result.signals.isNotEmpty())
        val ids = result.signals.map { it.strategyId }.toSet()
        assertTrue(ids.containsAll(setOf(
            "ema_trend", "macd_rsi_momentum", "bollinger_rsi_reversion",
            "donchian_volume_breakout", "vwap_bias", "smc_fvg_sweep_bos",
            "session_amd_accumulation_manipulation_distribution", "order_block_structure_confirmation",
            "atr_volatility_guard", "institutional_trend_analysis", "volume_profile_value_area", "poc_reclaim_rejection",
            "ict_prior_day_liquidity_raid", "wyckoff_spring_upthrust", "auction_hvn_lvn_context"
        )))
        assertTrue(result.signals.all { it.score in 0..100 && it.explanation.isNotBlank() })
        assertTrue(result.signals.first { it.strategyId == "institutional_trend_analysis" }.explanation.isNotBlank())
        assertFalse(result.eligibleStrategies.contains("institutional_trend_analysis"))
    }

    @Test fun insufficientCandlesFailClosed() {
        val result = StrategyIndicatorLibrary.evaluate(candles(20), MarketRegime.RANGING)
        assertFalse(result.indicators.valid)
        assertEquals(SetupDirection.NEUTRAL, result.direction)
        assertEquals(0, result.confidence)
    }

    @Test fun directionalVotesAreNotInventedFromFlatMarket() {
        val flat = (0 until 100).map {
            MarketCandle(it.toLong(), 100.0, 100.1, 99.9, 100.0, 100.0)
        }
        val result = StrategyIndicatorLibrary.evaluate(flat, MarketRegime.RANGING)
        assertEquals(SetupDirection.NEUTRAL, result.direction)
    }
}
