package com.scalper.bot.trading

import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Regime-specific Forex research candidates; no method here submits orders. */
data class ForexRegimeCandidate(
    val strategyId: String, val symbol: String, val direction: Int, val regime: MarketRegime,
    val entry: Double, val stopPct: Double, val targetPct: Double, val confidence: Int, val reasons: List<String>
)

object ForexRegimeStrategies {
    const val MIN_BARS = 80
    private const val ATR_PERIOD = 14
    private const val MAX_STOP_PCT = 1.25

    fun evaluate(symbol: String, candles: Series): ForexRegimeCandidate? {
        if (GbpUsdStrategyLock.disabledFor(symbol)) return null // GBPUSD family is reserved exclusively for FOREX:MTF_BREAK_RETEST
        if (!ForexMarketUniverse.isForexStrategyPair(symbol) || candles.size < MIN_BARS || !valid(candles)) return null
        return when (RegimeDetector.detect(candles).regime) {
            MarketRegime.TRENDING -> trendContinuation(symbol, candles)
            MarketRegime.RANGING -> meanReversion(symbol, candles, MarketRegime.RANGING)
            MarketRegime.VOLATILE -> volatilityBreakout(symbol, candles)
            MarketRegime.LOW_LIQUIDITY, MarketRegime.UNKNOWN -> null
        }
    }

    private fun trendContinuation(symbol: String, s: Series): ForexRegimeCandidate? {
        val i = s.size - 1
        val e20 = Indicators.ema(s.c, 20); val e50 = Indicators.ema(s.c, 50)
        val atr = Indicators.atr(s.h, s.l, s.c, ATR_PERIOD); val rsi = Indicators.rsi(s.c, 14)
        if (!listOf(e20[i], e50[i], atr[i], rsi[i]).all { it.isFinite() } || atr[i] <= 0.0) return null
        val high = (i - 20 until i).maxOf { s.h[it] }; val low = (i - 20 until i).minOf { s.l[it] }
        val dir = when {
            e20[i] > e50[i] && s.c[i] > high && s.c[i] > s.o[i] && rsi[i] in 52.0..75.0 -> 1
            e20[i] < e50[i] && s.c[i] < low && s.c[i] < s.o[i] && rsi[i] in 25.0..48.0 -> -1
            else -> 0
        }
        if (dir == 0) return null
        val stop = 1.5 * atr[i] / s.c[i] * 100.0
        if (stop !in 0.02..MAX_STOP_PCT) return null
        return ForexRegimeCandidate("FOREX:REGIME_TREND", symbol, dir, MarketRegime.TRENDING, s.c[i], stop, stop * 2.0, 78,
            listOf("EMA20/EMA50 aligned", "Closed-candle range breakout", "RSI confirms momentum"))
    }

    private fun meanReversion(symbol: String, s: Series, regime: MarketRegime): ForexRegimeCandidate? {
        if (regime != MarketRegime.RANGING || s.size < MIN_BARS || !valid(s)) return null
        val i = s.size - 1
        val mean = Indicators.ema(s.c, 20)[i]; val rsi = Indicators.rsi(s.c, 14)[i]
        val atr = Indicators.atr(s.h, s.l, s.c, ATR_PERIOD)[i]
        val sample = (i - 19..i).map { s.c[it] }; val avg = sample.average()
        val sd = sqrt(sample.sumOf { (it - avg) * (it - avg) } / sample.size)
        if (!listOf(mean, rsi, atr, sd).all { it.isFinite() } || atr <= 0.0 || sd <= 0.0) return null
        val z = (s.c[i] - mean) / sd
        val bull = s.c[i] > s.o[i] && s.c[i] > s.c[i - 1]
        val bear = s.c[i] < s.o[i] && s.c[i] < s.c[i - 1]
        val dir = when { z <= -1.5 && rsi <= 35.0 && bull -> 1; z >= 1.5 && rsi >= 65.0 && bear -> -1; else -> 0 }
        if (dir == 0) return null
        val stop = (1.25 * atr / s.c[i] * 100.0).coerceIn(0.02, MAX_STOP_PCT)
        val target = abs(mean / s.c[i] - 1.0) * 100.0
        if (!target.isFinite() || target < stop * 1.1) return null
        return ForexRegimeCandidate("FOREX:REGIME_MEAN_REVERSION", symbol, dir, regime, s.c[i], stop, target, 75,
            listOf("Ranging regime", "Price deviation " + z + " standard deviations from EMA20", "RSI exhaustion and reversal close", "Target reverts toward EMA20"))
    }

    private fun volatilityBreakout(symbol: String, s: Series): ForexRegimeCandidate? {
        val i = s.size - 1
        val atr = Indicators.atr(s.h, s.l, s.c, ATR_PERIOD)[i]
        val avgVolume = s.v.copyOfRange(i - 20, i).average()
        if (!atr.isFinite() || atr <= 0.0 || !avgVolume.isFinite() || avgVolume <= 0.0) return null
        val high = (i - 12 until i).maxOf { s.h[it] }; val low = (i - 12 until i).minOf { s.l[it] }
        val dir = when { s.c[i] > high && s.c[i] > s.o[i] && s.v[i] >= avgVolume * 1.8 -> 1
            s.c[i] < low && s.c[i] < s.o[i] && s.v[i] >= avgVolume * 1.8 -> -1; else -> 0 }
        if (dir == 0) return null
        val stop = 1.2 * atr / s.c[i] * 100.0
        if (stop !in 0.02..MAX_STOP_PCT) return null
        return ForexRegimeCandidate("FOREX:REGIME_VOLATILITY_BREAKOUT", symbol, dir, MarketRegime.VOLATILE, s.c[i], stop, stop * 2.0, 72,
            listOf("Volatility expansion", "Twelve-bar range break", "Relative volume confirms participation"))
    }

    private fun valid(s: Series): Boolean = s.c.indices.all { i ->
        s.o[i].isFinite() && s.h[i].isFinite() && s.l[i].isFinite() && s.c[i].isFinite() && s.v[i].isFinite() &&
            s.o[i] > 0.0 && s.h[i] >= max(s.o[i], s.c[i]) && s.l[i] <= minOf(s.o[i], s.c[i]) &&
            s.l[i] > 0.0 && s.c[i] > 0.0 && s.v[i] >= 0.0
    }
}
