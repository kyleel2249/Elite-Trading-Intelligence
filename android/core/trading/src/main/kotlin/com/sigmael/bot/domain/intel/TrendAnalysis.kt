package com.sigmael.bot.domain.intel

import com.sigmael.bot.domain.MarketBar
import com.sigmael.bot.domain.TradeDirection

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class TrendState { STRONG_UP, UP, STRONG_DOWN, DOWN, SIDEWAYS, PULLBACK, TRANSITION, INSUFFICIENT_DATA }
enum class TrendEvidenceFamily { STRUCTURE, DIRECTIONAL_MOMENTUM, PARTICIPATION, VOLATILITY, PRICE_LOCATION }

data class TrendFamilyEvidence(val family: TrendEvidenceFamily, val direction: TradeDirection, val score: Int, val explanation: String)
data class TrendTimeframeResult(val timeframe: String, val direction: TradeDirection, val strength: Int, val state: TrendState, val reasons: List<String>)
data class TrendAnalysisResult(
    val direction: TradeDirection,
    val state: TrendState,
    val strength: Int,
    val confidence: Int,
    val continuationScore: Int,
    val reversalRiskScore: Int,
    val atrPercent: Double?,
    val emaFast: Double?,
    val emaSlow: Double?,
    val evidence: List<TrendFamilyEvidence>,
    val reasons: List<String>,
    val warnings: List<String>
) {
    val valid: Boolean get() = state != TrendState.INSUFFICIENT_DATA
}

/**
 * Closed-candle trend intelligence. Decision support only: it emits no orders and never overrides risk,
 * session, strategy-governance, account, instrument, or execution controls.
 */
object TrendAnalysisEngine {
    const val MIN_BARS = 60
    private const val FAST_EMA = 20
    private const val SLOW_EMA = 50
    private const val ATR_PERIOD = 14

    fun evaluate(candles: List<MarketBar>): TrendAnalysisResult {
        val bars = candles.takeLast(250)
        if (bars.size < MIN_BARS || bars.any { !it.isValid() } ||
            bars.zipWithNext().any { (a, b) -> b.openedAtMillis <= a.openedAtMillis }) return insufficient()

        val closes = bars.map { it.close }
        val fast = ema(closes, FAST_EMA)
        val slow = ema(closes, SLOW_EMA)
        val last = bars.last()
        val previous = bars[bars.lastIndex - 1]
        val trueRanges = bars.indices.map { i ->
            if (i == 0) bars[i].high - bars[i].low else max(
                bars[i].high - bars[i].low,
                max(abs(bars[i].high - bars[i - 1].close), abs(bars[i].low - bars[i - 1].close))
            )
        }
        val atr = trueRanges.takeLast(ATR_PERIOD).average()
        if (!atr.isFinite() || atr <= 0.0 || last.close <= 0.0) return insufficient()
        val atrPct = atr / last.close * 100.0
        val emaGapAtr = (fast - slow) / atr
        val fastSlopeAtr = (fast - ema(closes.dropLast(5), FAST_EMA)) / atr
        val location = (last.close - fast) / atr
        val recent = bars.takeLast(20)
        val volumeBase = bars.dropLast(1).takeLast(20).map { it.volume }.average()
        val volumeRatio = if (volumeBase > 0.0) last.volume / volumeBase else 1.0

        val swingHighs = pivotValues(bars.map { it.high }, high = true)
        val swingLows = pivotValues(bars.map { it.low }, high = false)
        val structureDir = when {
            swingHighs.size >= 2 && swingLows.size >= 2 &&
                swingHighs.last() > swingHighs[swingHighs.lastIndex - 1] &&
                swingLows.last() > swingLows[swingLows.lastIndex - 1] -> TradeDirection.LONG
            swingHighs.size >= 2 && swingLows.size >= 2 &&
                swingHighs.last() < swingHighs[swingHighs.lastIndex - 1] &&
                swingLows.last() < swingLows[swingLows.lastIndex - 1] -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val momentumDir = when {
            emaGapAtr > 0.12 && fastSlopeAtr > 0.04 -> TradeDirection.LONG
            emaGapAtr < -0.12 && fastSlopeAtr < -0.04 -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val participationDir = when {
            volumeRatio >= 1.15 && last.close > last.open -> TradeDirection.LONG
            volumeRatio >= 1.15 && last.close < last.open -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val locationDir = when {
            location > 0.08 -> TradeDirection.LONG
            location < -0.08 -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val rangeEfficiency = abs(last.close - bars.first().close) /
            bars.zipWithNext().sumOf { (a, b) -> abs(b.close - a.close) }.coerceAtLeast(1e-12)
        val volatilityDir = when {
            rangeEfficiency >= 0.38 && emaGapAtr > 0.0 -> TradeDirection.LONG
            rangeEfficiency >= 0.38 && emaGapAtr < 0.0 -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val evidence = listOf(
            TrendFamilyEvidence(TrendEvidenceFamily.STRUCTURE, structureDir, if (structureDir == TradeDirection.NEUTRAL) 0 else 25, "Confirmed sequence of higher/lower swing highs and lows"),
            TrendFamilyEvidence(TrendEvidenceFamily.DIRECTIONAL_MOMENTUM, momentumDir, if (momentumDir == TradeDirection.NEUTRAL) 0 else 25, "EMA20/EMA50 separation and normalized EMA slope"),
            TrendFamilyEvidence(TrendEvidenceFamily.PARTICIPATION, participationDir, if (participationDir == TradeDirection.NEUTRAL) 0 else 15, "Latest closed candle direction with relative volume"),
            TrendFamilyEvidence(TrendEvidenceFamily.VOLATILITY, volatilityDir, if (volatilityDir == TradeDirection.NEUTRAL) 0 else 15, "Directional path efficiency"),
            TrendFamilyEvidence(TrendEvidenceFamily.PRICE_LOCATION, locationDir, if (locationDir == TradeDirection.NEUTRAL) 0 else 20, "Close relative to EMA20 normalized by ATR")
        )
        val long = evidence.filter { it.direction == TradeDirection.LONG }.sumOf { it.score }
        val short = evidence.filter { it.direction == TradeDirection.SHORT }.sumOf { it.score }
        val margin = abs(long - short)
        val direction = when {
            long >= 40 && long > short -> TradeDirection.LONG
            short >= 40 && short > long -> TradeDirection.SHORT
            else -> TradeDirection.NEUTRAL
        }
        val opposing = if (direction == TradeDirection.LONG) short else if (direction == TradeDirection.SHORT) long else max(long, short)
        val strength = max(long, short).coerceIn(0, 100)
        val reversalRisk = (opposing * 0.65 + if (direction != TradeDirection.NEUTRAL && location * sign(direction) < -0.35) 20 else 0).toInt().coerceIn(0, 100)
        val pullback = direction != TradeDirection.NEUTRAL && location * sign(direction) < -0.25 &&
            (fast - slow) * sign(direction) > 0.0
        val state = when {
            direction == TradeDirection.NEUTRAL && rangeEfficiency < 0.25 -> TrendState.SIDEWAYS
            direction == TradeDirection.NEUTRAL -> TrendState.TRANSITION
            pullback -> TrendState.PULLBACK
            strength >= 75 -> if (direction == TradeDirection.LONG) TrendState.STRONG_UP else TrendState.STRONG_DOWN
            else -> if (direction == TradeDirection.LONG) TrendState.UP else TrendState.DOWN
        }
        val confidence = (margin + min(long, short) / 3).coerceIn(0, 100)
        val continuation = (strength - reversalRisk / 2).coerceIn(0, 100)
        val reasons = evidence.filter { it.direction != TradeDirection.NEUTRAL }.map { "${it.family}: ${it.explanation}" }
        val warnings = buildList {
            if (volumeBase <= 0.0) add("Volume baseline unavailable; participation evidence is neutral.")
            if (atrPct > 2.5) add("Elevated ATR%; trend score is descriptive and execution conditions need separate review.")
            if (direction == TradeDirection.NEUTRAL) add("No directional trend has sufficient independent evidence.")
            if (pullback) add("Counter-trend price location suggests a pullback; continuation is not an entry signal.")
        }
        return TrendAnalysisResult(direction, state, strength, confidence, continuation, reversalRisk, atrPct, fast, slow, evidence, reasons, warnings)
    }

    /** Higher timeframe has the greatest weight; a fast counter-move is labelled a pullback, not a new trend. */
    fun evaluateMultiTimeframe(higher: List<MarketBar>, middle: List<MarketBar>, lower: List<MarketBar>): MultiTimeframeTrendResult {
        val h = evaluate(higher); val m = evaluate(middle); val l = evaluate(lower)
        if (!h.valid || !m.valid || !l.valid) return MultiTimeframeTrendResult(
            TradeDirection.NEUTRAL, TrendState.INSUFFICIENT_DATA, 0, listOf(h, m, l), listOf("All three timeframes require at least $MIN_BARS valid closed candles.")
        )
        val conflict = h.direction != TradeDirection.NEUTRAL && m.direction != TradeDirection.NEUTRAL && h.direction != m.direction
        val aligned = h.direction != TradeDirection.NEUTRAL && h.direction == m.direction
        val fastCounter = aligned && l.direction != TradeDirection.NEUTRAL && l.direction != h.direction
        val direction = if (aligned) h.direction else TradeDirection.NEUTRAL
        val strength = if (aligned) (h.strength * 0.45 + m.strength * 0.35 + l.strength * 0.20).toInt() else 0
        val state = when {
            conflict -> TrendState.TRANSITION
            fastCounter -> TrendState.PULLBACK
            !aligned -> TrendState.SIDEWAYS
            strength >= 75 -> if (direction == TradeDirection.LONG) TrendState.STRONG_UP else TrendState.STRONG_DOWN
            else -> if (direction == TradeDirection.LONG) TrendState.UP else TrendState.DOWN
        }
        val warnings = buildList {
            if (conflict) add("Higher and middle timeframe conflict: directional authorization withheld.")
            if (fastCounter) add("Lower timeframe countertrend move: wait for lower-timeframe re-alignment.")
            if (!aligned) add("Higher and middle timeframe agreement is required for directional bias.")
        }
        return MultiTimeframeTrendResult(direction, state, strength, listOf(h, m, l), warnings)
    }

    private fun sign(direction: TradeDirection) = if (direction == TradeDirection.LONG) 1.0 else if (direction == TradeDirection.SHORT) -1.0 else 0.0
    private fun ema(values: List<Double>, period: Int): Double {
        if (values.isEmpty()) return 0.0
        val seed = values.take(period).average()
        val alpha = 2.0 / (period + 1.0)
        return values.drop(period).fold(seed) { acc, value -> alpha * value + (1.0 - alpha) * acc }
    }
    private fun pivotValues(values: List<Double>, high: Boolean): List<Double> {
        if (values.size < 7) return emptyList()
        return (2 until values.size - 2).filter { i ->
            if (high) (i - 2..i + 2).all { j -> j == i || values[i] >= values[j] }
            else (i - 2..i + 2).all { j -> j == i || values[i] <= values[j] }
        }.takeLast(4).map { values[it] }
    }
    private fun insufficient() = TrendAnalysisResult(TradeDirection.NEUTRAL, TrendState.INSUFFICIENT_DATA, 0, 0, 0, 0, null, null, null, emptyList(), emptyList(), listOf("At least $MIN_BARS valid, strictly time-ordered closed candles are required."))
}

data class MultiTimeframeTrendResult(
    val direction: TradeDirection,
    val state: TrendState,
    val strength: Int,
    val timeframes: List<TrendAnalysisResult>,
    val warnings: List<String>
)
