package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class StrategyFamily {
    TREND_FOLLOWING, MOMENTUM, MEAN_REVERSION, BREAKOUT, SMART_MONEY_CONCEPTS, VOLATILITY_FILTER
}

enum class IndicatorId {
    EMA_9, EMA_21, EMA_50, SMA_20, RSI_14, MACD_12_26_9, BOLLINGER_20_UPPER, BOLLINGER_20_LOWER,
    ATR_14, VWAP, STOCHASTIC_14_3, ADX_PROXY_14, VOLUME_SMA_20, DONCHIAN_20_HIGH, DONCHIAN_20_LOW,
    CCI_20, OBV_20, ROC_12, VOLUME_PROFILE_POC, VOLUME_PROFILE_VAH, VOLUME_PROFILE_VAL, HVN_NEAREST, LVN_NEAREST, PRIOR_DAY_HIGH, PRIOR_DAY_LOW
}

data class StrategySignal(
    val strategyId: String,
    val family: StrategyFamily,
    val direction: SetupDirection,
    val score: Int,
    val explanation: String
)

data class IndicatorSnapshot(
    val values: Map<IndicatorId, Double>,
    val valid: Boolean,
    val warnings: List<String> = emptyList()
)

data class StrategyLibraryResult(
    val indicators: IndicatorSnapshot,
    val signals: List<StrategySignal>,
    val longScore: Int,
    val shortScore: Int,
    val direction: SetupDirection,
    val confidence: Int,
    val eligibleStrategies: List<String>,
    val rejectedStrategies: List<String>
)

/**
 * Shared, deterministic strategy and indicator library. Strategies consume real OHLCV candles and emit explainable
 * votes only; they never place orders or bypass the portfolio risk / execution layers.
 */
object StrategyIndicatorLibrary {
    val availableIndicators = IndicatorId.values().toList()
    val availableFamilies = StrategyFamily.values().toList()

    fun evaluate(candles: List<MarketCandle>, regime: MarketRegime, sessionAmd: SessionAmdAssessment? = null, orderFlow: OrderBookStrategyAssessment? = null, market: ContextInputs? = null): StrategyLibraryResult {
        val c = candles.takeLast(250)
        if (c.size < 55 || c.any { !it.isValid() }) {
            return StrategyLibraryResult(
                IndicatorSnapshot(emptyMap(), false, listOf("At least 55 valid OHLCV candles are required")),
                emptyList(), 0, 0, SetupDirection.NEUTRAL, 0, emptyList(),
                listOf("All strategies: insufficient or malformed candle history")
            )
        }
        val closes = c.map { it.close }
        val highs = c.map { it.high }
        val lows = c.map { it.low }
        val volumes = c.map { it.volume }
        val last = c.last()
        val ema9 = ema(closes, 9)
        val ema21 = ema(closes, 21)
        val ema50 = ema(closes, 50)
        val sma20 = closes.takeLast(20).average()
        val rsi = rsi(closes, 14)
        val macdFast = ema(closes, 12)
        val macdSlow = ema(closes, 26)
        val macd = macdFast - macdSlow
        val signalLine = ema(closes.takeLast(35).let { series ->
            series.indices.map { i -> ema(series.take(i + 1), 12) - ema(series.take(i + 1), 26) }
        }, 9)
        val macdHist = macd - signalLine
        val sd = sqrt(closes.takeLast(20).map { (it - sma20) * (it - sma20) }.average())
        val trueRanges = c.zipWithNext().map { (previous, current) ->
            max(current.high - current.low, max(abs(current.high - previous.close), abs(current.low - previous.close)))
        }
        val atr = trueRanges.takeLast(14).average()
        val typical = c.takeLast(20).map { (it.high + it.low + it.close) / 3.0 }
        val typicalMean = typical.average()
        val meanDeviation = typical.map { abs(it - typicalMean) }.average().coerceAtLeast(1e-12)
        val cci = (typical.last() - typicalMean) / (0.015 * meanDeviation)
        val obv = c.takeLast(20).zipWithNext().fold(0.0) { acc, pair ->
            acc + when { pair.second.close > pair.first.close -> pair.second.volume
                         pair.second.close < pair.first.close -> -pair.second.volume
                         else -> 0.0 }
        }
        val rocBase = closes[closes.lastIndex - 12]
        val roc = if (rocBase > 0.0) (last.close / rocBase - 1.0) * 100.0 else 0.0
        val vwapVol = c.takeLast(20).sumOf { it.volume }
        val vwap = if (vwapVol > 0.0) c.takeLast(20).sumOf { ((it.high + it.low + it.close) / 3.0) * it.volume } / vwapVol else sma20
        val lowest = lows.takeLast(14).minOrNull() ?: last.low
        val highest = highs.takeLast(14).maxOrNull() ?: last.high
        val stoch = if (highest > lowest) (last.close - lowest) / (highest - lowest) * 100.0 else 50.0
        val volMean = volumes.takeLast(20).average().coerceAtLeast(1e-12)
        val volRatio = last.volume / volMean
        val prevHigh = highs.dropLast(1).takeLast(20).maxOrNull() ?: last.high
        val prevLow = lows.dropLast(1).takeLast(20).minOrNull() ?: last.low
        val directionalMoves = c.takeLast(14).zipWithNext().map { (a,b) -> abs((b.high-b.low) - (a.high-a.low)) }
        val adxProxy = if (atr > 0) (directionalMoves.average() / atr * 100.0).coerceIn(0.0,100.0) else 0.0

        val values = mapOf(
            IndicatorId.EMA_9 to ema9, IndicatorId.EMA_21 to ema21, IndicatorId.EMA_50 to ema50,
            IndicatorId.SMA_20 to sma20, IndicatorId.RSI_14 to rsi, IndicatorId.MACD_12_26_9 to macdHist,
            IndicatorId.BOLLINGER_20_UPPER to (sma20 + 2 * sd), IndicatorId.BOLLINGER_20_LOWER to (sma20 - 2 * sd), IndicatorId.ATR_14 to atr,
            IndicatorId.VWAP to vwap, IndicatorId.STOCHASTIC_14_3 to stoch,
            IndicatorId.ADX_PROXY_14 to adxProxy, IndicatorId.VOLUME_SMA_20 to volMean,
            IndicatorId.DONCHIAN_20_HIGH to prevHigh, IndicatorId.DONCHIAN_20_LOW to prevLow,
            IndicatorId.CCI_20 to cci, IndicatorId.OBV_20 to obv, IndicatorId.ROC_12 to roc
        )
        val signals = mutableListOf<StrategySignal>()
        fun add(id: String, family: StrategyFamily, dir: SetupDirection, score: Int, why: String) {
            signals += StrategySignal(id, family, dir, score.coerceIn(0,100), why)
        }

        // Independent trend intelligence: structure, momentum, participation, volatility and price location.
        // This remains an analytical vote; execution and all existing live approval gates remain authoritative.
        val trendAnalysis = TrendAnalysisEngine.evaluate(c)
        add(
            "institutional_trend_analysis",
            StrategyFamily.TREND_FOLLOWING,
            trendAnalysis.direction,
            if (trendAnalysis.valid) trendAnalysis.strength else 0,
            (trendAnalysis.reasons + trendAnalysis.warnings).joinToString("; ")
                .ifBlank { "Trend engine requires more valid, strictly ordered closed candles." }
        )
        // Trend-following: EMA stack and price location.
        add("ema_trend", StrategyFamily.TREND_FOLLOWING,
            when { ema9 > ema21 && ema21 > ema50 && last.close > ema21 -> SetupDirection.LONG
                   ema9 < ema21 && ema21 < ema50 && last.close < ema21 -> SetupDirection.SHORT
                   else -> SetupDirection.NEUTRAL },
            if (ema9 > ema21 && ema21 > ema50 || ema9 < ema21 && ema21 < ema50) 78 else 0,
            "EMA 9/21/50 alignment and price confirmation")
        // Momentum: MACD histogram and RSI regime.
        add("macd_rsi_momentum", StrategyFamily.MOMENTUM,
            when { macdHist > 0 && rsi in 52.0..72.0 -> SetupDirection.LONG
                   macdHist < 0 && rsi in 28.0..48.0 -> SetupDirection.SHORT
                   else -> SetupDirection.NEUTRAL },
            if (abs(macdHist) > 0 && (rsi in 28.0..48.0 || rsi in 52.0..72.0)) 72 else 0,
            "MACD histogram with RSI momentum regime")
        // Mean reversion is only eligible in ranging conditions.
        val upper = sma20 + 2 * sd
        val lower = sma20 - 2 * sd
        add("bollinger_rsi_reversion", StrategyFamily.MEAN_REVERSION,
            when { regime == MarketRegime.RANGING && last.close < lower && rsi < 35 -> SetupDirection.LONG
                   regime == MarketRegime.RANGING && last.close > upper && rsi > 65 -> SetupDirection.SHORT
                   else -> SetupDirection.NEUTRAL },
            if (regime == MarketRegime.RANGING && (last.close < lower && rsi < 35 || last.close > upper && rsi > 65)) 75 else 0,
            "Bollinger band extreme and RSI exhaustion; disabled outside ranges")
        // Breakout: Donchian close beyond prior range with volume confirmation.
        add("donchian_volume_breakout", StrategyFamily.BREAKOUT,
            when { last.close > prevHigh && volRatio >= 1.2 -> SetupDirection.LONG
                   last.close < prevLow && volRatio >= 1.2 -> SetupDirection.SHORT
                   else -> SetupDirection.NEUTRAL },
            if (last.close > prevHigh && volRatio >= 1.2 || last.close < prevLow && volRatio >= 1.2) 80 else 0,
            "20-candle Donchian breakout with volume confirmation")
        // VWAP: intraday directional bias, not a standalone entry.
        add("vwap_bias", StrategyFamily.TREND_FOLLOWING,
            when { last.close > vwap && ema9 > ema21 -> SetupDirection.LONG
                   last.close < vwap && ema9 < ema21 -> SetupDirection.SHORT
                   else -> SetupDirection.NEUTRAL },
            if (last.close > vwap && ema9 > ema21 || last.close < vwap && ema9 < ema21) 65 else 0,
            "VWAP location confirmed by fast EMA alignment")
        // Smart-money structure is supplied by the institutional candle engine, retained as a distinct vote.
        val smc = InstitutionalCandleIntelligence.analyze(c)
        add("smc_fvg_sweep_bos", StrategyFamily.SMART_MONEY_CONCEPTS, smc.direction, smc.score,
            smc.reasons.joinToString("; ").ifBlank { "FVG, liquidity sweep and BOS confluence" })
        // Session-aware AMD is a first-class strategy vote; legacy candle sweep remains the fallback.
        val amdDirection = sessionAmd?.takeIf {
            it.phase == AmdPhase.DISTRIBUTION || (it.phase == AmdPhase.MANIPULATION && it.liquiditySweep != null)
        }?.direction ?: when {
            smc.bullishSweep && last.close > last.open -> SetupDirection.LONG
            smc.bearishSweep && last.close < last.open -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val amdScore = sessionAmd?.confidence ?: if (amdDirection != SetupDirection.NEUTRAL) 72 else 0
        add("session_amd_accumulation_manipulation_distribution", StrategyFamily.SMART_MONEY_CONCEPTS, amdDirection,
            if (amdDirection != SetupDirection.NEUTRAL) amdScore else 0,
            sessionAmd?.explanation ?: "Candle-only AMD proxy: liquidity sweep and directional reclaim required")
        // Live top-of-book depth imbalance is an independent order-flow vote, not a candle substitute.
        val bookDirection = orderFlow?.takeIf { it.executable }?.direction ?: SetupDirection.NEUTRAL
        add("live_order_book_depth_imbalance", StrategyFamily.SMART_MONEY_CONCEPTS, bookDirection,
            if (bookDirection != SetupDirection.NEUTRAL) (55 + kotlin.math.abs(orderFlow?.imbalancePct ?: 0.0) * 0.8).toInt().coerceAtMost(90) else 0,
            orderFlow?.warning ?: "No current order-book snapshot supplied")
        // Order-block proxy: last opposing candle before a structure break, with close-through confirmation.
        val recent = c.dropLast(1).takeLast(8)
        val bullishOb = recent.lastOrNull { it.close < it.open }
        val bearishOb = recent.lastOrNull { it.close > it.open }
        val obDirection = when {
            smc.bullishBreakOfStructure && bullishOb != null && last.close > bullishOb.high -> SetupDirection.LONG
            smc.bearishBreakOfStructure && bearishOb != null && last.close < bearishOb.low -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        add("order_block_structure_confirmation", StrategyFamily.SMART_MONEY_CONCEPTS, obDirection,
            if (obDirection != SetupDirection.NEUTRAL) 70 else 0,
            "Opposing candle block confirmed by structure break and close-through")
        val volatilitySafe = atr / last.close * 100.0 <= 2.5
        add("atr_volatility_guard", StrategyFamily.VOLATILITY_FILTER,
            if (volatilitySafe) SetupDirection.NEUTRAL else SetupDirection.NEUTRAL,
            if (volatilitySafe) 100 else 0,
            if (volatilitySafe) "ATR percentage within standard volatility guard" else "ATR percentage too high; require reduced risk or no entry")

        // Auction/ICT/Wyckoff confluence is a separate vote layer, not an order command.
        val auctionSnapshot = AuctionMarketStrategyEngine.evaluate(candles)
        signals += auctionSnapshot.signals
        signals += PersonaStrategies.evaluate(c, orderFlow, market)

        // The composite trend record is visible and auditable, but is not counted as an extra vote beside its component indicators.
        val eligible = signals.filter { it.strategyId != "institutional_trend_analysis" && it.score >= 55 && it.direction != SetupDirection.NEUTRAL }
        val rejected = signals.filter { it !in eligible }.map { "${it.strategyId}: no qualified directional signal (score=${it.score})" } +
            if (!volatilitySafe) listOf("atr_volatility_guard: high volatility") else emptyList()
        // Indicators that read the same thing are one piece of evidence: each family counts once, at its strongest vote.
        val technical = eligible.filter { it.strategyId !in PersonaStrategies.CONTEXT_AGENT_IDS }
        val context = eligible.filter { it.strategyId in PersonaStrategies.CONTEXT_AGENT_IDS }
        fun independent(list: List<StrategySignal>, side: SetupDirection) =
            list.filter { it.direction == side }.groupBy(::evidenceFamilyOf).values.sumOf { family -> family.maxOf { it.score } }
        val technicalLong = independent(technical, SetupDirection.LONG)
        val technicalShort = independent(technical, SetupDirection.SHORT)
        // Chart-based families alone must reach the threshold; context agents only tip or contest it.
        val longScore = technicalLong + independent(context, SetupDirection.LONG)
        val shortScore = technicalShort + independent(context, SetupDirection.SHORT)
        val direction = when {
            technicalLong >= 100 && longScore > shortScore * 1.15 -> SetupDirection.LONG
            technicalShort >= 100 && shortScore > longScore * 1.15 -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val maxScore = max(longScore, shortScore)
        val dominantDirection = if (longScore >= shortScore) SetupDirection.LONG else SetupDirection.SHORT
        val dominantVotes = eligible.count { it.direction == dominantDirection }
        val confidence = (maxScore / max(1, dominantVotes)).coerceIn(0,100)
        return StrategyLibraryResult(
            IndicatorSnapshot(values + auctionSnapshot.indicators.mapKeys { (key, _) -> when (key) {
                AuctionIndicatorId.VOLUME_PROFILE_POC -> IndicatorId.VOLUME_PROFILE_POC
                AuctionIndicatorId.VOLUME_PROFILE_VAH -> IndicatorId.VOLUME_PROFILE_VAH
                AuctionIndicatorId.VOLUME_PROFILE_VAL -> IndicatorId.VOLUME_PROFILE_VAL
                AuctionIndicatorId.HVN_NEAREST -> IndicatorId.HVN_NEAREST
                AuctionIndicatorId.LVN_NEAREST -> IndicatorId.LVN_NEAREST
                AuctionIndicatorId.PRIOR_DAY_HIGH -> IndicatorId.PRIOR_DAY_HIGH
                AuctionIndicatorId.PRIOR_DAY_LOW -> IndicatorId.PRIOR_DAY_LOW
            } }, true, auctionSnapshot.warnings), signals, longScore, shortScore, direction, confidence,
            eligible.map { it.strategyId }, rejected
        )
    }

    /**
     * The independent evidence family a signal belongs to. EMA trend and VWAP bias are one trend reading; the three
     * smart-money candle signals are one structure reading; live order-book depth is separate because it is not candle data.
     */
    fun evidenceFamilyOf(signal: StrategySignal): String =
        if (signal.strategyId == ORDER_BOOK_ID) "ORDER_FLOW" else signal.family.name

    private const val ORDER_BOOK_ID = "live_order_book_depth_imbalance"

    private fun ema(values: List<Double>, period: Int): Double {
        if (values.isEmpty()) return 0.0
        val alpha = 2.0 / (period + 1.0)
        return values.drop(1).fold(values.first()) { acc, value -> alpha * value + (1 - alpha) * acc }
    }

    private fun rsi(values: List<Double>, period: Int): Double {
        if (values.size <= period) return 50.0
        val changes = values.zipWithNext { a,b -> b-a }.takeLast(period)
        val gain = changes.filter { it > 0 }.sumOf { it } / period
        val loss = -changes.filter { it < 0 }.sumOf { it } / period
        return when { loss == 0.0 && gain == 0.0 -> 50.0; loss == 0.0 -> 100.0; else -> 100.0 - 100.0 / (1.0 + gain/loss) }
    }
}
