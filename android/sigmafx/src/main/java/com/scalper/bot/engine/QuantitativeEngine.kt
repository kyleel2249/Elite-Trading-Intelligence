package com.scalper.bot.engine

import kotlin.math.max
import kotlin.math.min

object QuantitativeEngine {

    data class EngineOutput(
        val analyzedCandles: List<CandleAnalysis>,
        val fvgAndObZones: List<ChartZone>,
        val structureLines: List<StructureLine>,
        val supportLevels: List<Float>,
        val resistanceLevels: List<Float>,
        val rolling24hHigh: Float,
        val rolling24hLow: Float
    )

    fun processMarketData(
        rawCandles: List<CandleAnalysis>,
        activeEngines: Set<EngineSuite>,
        enabledModules: Set<StrategyModule>,
        intel: LiquidityIntelSnapshot
    ): EngineOutput {
        if (rawCandles.size < 5) {
            return EngineOutput(rawCandles, emptyList(), emptyList(), emptyList(), emptyList(), 0f, 0f)
        }

        val zones = mutableListOf<ChartZone>()
        val structureLines = mutableListOf<StructureLine>()
        val enriched = rawCandles.toMutableList()

        val rollingHigh = rawCandles.maxOf { it.high }
        val rollingLow = rawCandles.minOf { it.low }

        if (StrategyModule.ROLLING_24H_HL in enabledModules) {
            structureLines.add(StructureLine(0, rawCandles.lastIndex, rollingHigh, "24H HIGH", false))
            structureLines.add(StructureLine(0, rawCandles.lastIndex, rollingLow, "24H LOW", true))
        }
        if (StrategyModule.SESSION_HL_FORECAST in enabledModules) {
            val latestAtr = rawCandles.last().atr
            structureLines.add(StructureLine(rawCandles.lastIndex - 4, rawCandles.lastIndex, rawCandles.last().close + latestAtr * 2.2f, "SESS EST H", false))
            structureLines.add(StructureLine(rawCandles.lastIndex - 4, rawCandles.lastIndex, rawCandles.last().close - latestAtr * 2.2f, "SESS EST L", true))
        }

        for (i in 2 until rawCandles.size) {
            val c0 = rawCandles[i - 2]
            val c2 = rawCandles[i]
            val c1 = rawCandles[i - 1]
            val tags = mutableListOf<String>()
            var bullishEvidence = 0
            var bearishEvidence = 0
            val bullishFvg = c0.high < c2.low
            val bearishFvg = c0.low > c2.high
            val sweptLow = c2.low < c0.low && c2.close > c0.low
            val sweptHigh = c2.high > c0.high && c2.close < c0.high
            val brokeUp = c2.close > c0.high && c1.close <= c0.high
            val brokeDown = c2.close < c0.low && c1.close >= c0.low

            if (StrategyModule.FVG in enabledModules && c0.high < c2.low) {
                tags.add("FVG+")
                zones.add(
                    ChartZone(
                        startIndex = i - 1,
                        endIndex = min(rawCandles.lastIndex, i + 5),
                        topPrice = c2.low,
                        bottomPrice = c0.high,
                        label = "FVG+",
                        isBullish = true,
                        isFvg = true
                    )
                )
                if (StrategyModule.ORDER_BLOCK in enabledModules && c0.close < c0.open) {
                    tags.add("OB+")
                    zones.add(
                        ChartZone(
                            startIndex = i - 2,
                            endIndex = min(rawCandles.lastIndex, i + 6),
                            topPrice = c0.open,
                            bottomPrice = c0.low,
                            label = "OB+",
                            isBullish = true,
                            isFvg = false
                        )
                    )
                }
            }

            if (StrategyModule.FVG in enabledModules && c0.low > c2.high) {
                tags.add("FVG-")
                zones.add(
                    ChartZone(
                        startIndex = i - 1,
                        endIndex = min(rawCandles.lastIndex, i + 5),
                        topPrice = c0.low,
                        bottomPrice = c2.high,
                        label = "FVG-",
                        isBullish = false,
                        isFvg = true
                    )
                )
                if (StrategyModule.ORDER_BLOCK in enabledModules && c0.close > c0.open) {
                    tags.add("OB-")
                    zones.add(
                        ChartZone(
                            startIndex = i - 2,
                            endIndex = min(rawCandles.lastIndex, i + 6),
                            topPrice = c0.high,
                            bottomPrice = c0.open,
                            label = "OB-",
                            isBullish = false,
                            isFvg = false
                        )
                    )
                }
            }

            if (sweptLow && StrategyModule.LIQUIDITY_SWEEP in enabledModules) {
                tags.add("SWEEP+")
                structureLines.add(StructureLine(i - 2, i, c0.low, "LIQ SWEEP", true))
            }
            if (sweptHigh && StrategyModule.LIQUIDITY_SWEEP in enabledModules) {
                tags.add("SWEEP-")
                structureLines.add(StructureLine(i - 2, i, c0.high, "LIQ SWEEP", false))
            }
            if (brokeUp || brokeDown) {
                val bullishBreak = brokeUp
                val structureTag = if (c2.ema20 > c2.ema50) "BOS" else "CHoCH/MSS"
                if (StrategyModule.BOS in enabledModules) tags.add(if (bullishBreak) "BOS+" else "BOS-")
                if (StrategyModule.CHOCH in enabledModules && (bullishBreak && c2.ema20 <= c2.ema50 || !bullishBreak && c2.ema20 >= c2.ema50)) {
                    tags.add(if (bullishBreak) "CHoCH+" else "CHoCH-")
                }
                if (StrategyModule.MSS in enabledModules) tags.add(if (bullishBreak) "MSS+" else "MSS-")
                if (StrategyModule.BOS in enabledModules || StrategyModule.CHOCH in enabledModules || StrategyModule.MSS in enabledModules) {
                    structureLines.add(StructureLine(i - 2, i, if (bullishBreak) c0.high else c0.low, structureTag, bullishBreak))
                }
            }

            var bullScore = 0
            var bearScore = 0

            if (StrategyModule.EMA_20_50 in enabledModules) {
                if (c2.close > c2.ema20 && c2.ema20 > c2.ema50) bullScore += 20 else bearScore += 20
            }
            if (StrategyModule.VWAP in enabledModules) {
                if (c2.close > c2.vwap) bullScore += 15 else bearScore += 15
            }
            if (StrategyModule.RSI in enabledModules || StrategyModule.STOCH_RSI in enabledModules) {
                if (StrategyModule.RSI in enabledModules && c2.rsi < 35f || StrategyModule.STOCH_RSI in enabledModules && c2.stochRsiK < 25f) bullScore += 20
                if (StrategyModule.RSI in enabledModules && c2.rsi > 65f || StrategyModule.STOCH_RSI in enabledModules && c2.stochRsiK > 75f) bearScore += 20
            }
            if (StrategyModule.MACD in enabledModules) {
                if (c2.macdHist > 0f) bullScore += 15 else bearScore += 15
            }
            if (StrategyModule.RELATIVE_VOLUME in enabledModules) {
                if (c2.rvol > 1.3f && c2.close > c2.open) bullScore += 15
                if (c2.rvol > 1.3f && c2.close < c2.open) bearScore += 15
            }

            // Candle-local technical evidence uses this candle and prior candles only.
            if (StrategyModule.SMC_CORE in enabledModules) {
                if (sweptLow) tags.add("SMC SWEEP+")
                if (sweptHigh) tags.add("SMC SWEEP-")
                if (brokeUp) tags.add("SMC BOS+")
                if (brokeDown) tags.add("SMC BOS-")
            }
            val bullishFvgSweep = bullishFvg && c2.low < c1.low && c2.close > c1.low
            val bearishFvgSweep = bearishFvg && c2.high > c1.high && c2.close < c1.high
            if (StrategyModule.FVG_LIQ_CONFLUENCE in enabledModules && (bullishFvgSweep || bearishFvgSweep)) {
                tags.add(if (bullishFvgSweep) "FVGxLIQ+" else "FVGxLIQ-")
            }
            if (StrategyModule.EMA_20_50 in enabledModules) {
                if (c2.ema20 > c2.ema50 && c2.close > c2.ema20) { tags.add("EMA BULL"); bullishEvidence++ }
                else if (c2.ema20 < c2.ema50 && c2.close < c2.ema20) { tags.add("EMA BEAR"); bearishEvidence++ }
            }
            if (StrategyModule.VWAP in enabledModules) {
                if (c2.close >= c2.vwap) { tags.add("VWAP+"); bullishEvidence++ }
                else { tags.add("VWAP-"); bearishEvidence++ }
            }
            if (StrategyModule.BOLLINGER_BANDS in enabledModules) {
                if (c2.close >= c2.bbUpper) { tags.add("BB UPPER"); bearishEvidence++ }
                else if (c2.close <= c2.bbLower) { tags.add("BB LOWER"); bullishEvidence++ }
                else tags.add("BB MID")
            }
            if (StrategyModule.RSI in enabledModules) {
                if (c2.rsi <= 30f) { tags.add("RSI OS"); bullishEvidence++ }
                else if (c2.rsi >= 70f) { tags.add("RSI OB"); bearishEvidence++ }
                else tags.add("RSI NEUTRAL")
            }
            if (StrategyModule.STOCH_RSI in enabledModules) {
                if (c2.stochRsiK <= 20f) { tags.add("STOCH OS"); bullishEvidence++ }
                else if (c2.stochRsiK >= 80f) { tags.add("STOCH OB"); bearishEvidence++ }
            }
            if (StrategyModule.MACD in enabledModules) {
                tags.add(if (c2.macdHist >= 0f) "MACD+" else "MACD-")
                if (c2.macdHist >= 0f) bullishEvidence++ else bearishEvidence++
            }
            if (StrategyModule.OBV in enabledModules && c2.obv != c1.obv) {
                tags.add(if (c2.obv > c1.obv) "OBV+" else "OBV-")
                if (c2.obv > c1.obv) bullishEvidence++ else bearishEvidence++
            }
            if (StrategyModule.ATR in enabledModules) tags.add(if (c2.atr > c1.atr) "ATR EXPAND" else "ATR CONTRACT")
            if (StrategyModule.RELATIVE_VOLUME in enabledModules && c2.rvol >= 1.5f) tags.add("RVOL " + "%.1f".format(java.util.Locale.US, c2.rvol) + "x")
            if (StrategyModule.MOMENTUM_TRADING in enabledModules) {
                val momentumUp = c2.close > c0.close && c2.macdHist > c1.macdHist
                val momentumDown = c2.close < c0.close && c2.macdHist < c1.macdHist
                if (momentumUp) { tags.add("MOMENTUM+"); bullishEvidence++ }
                if (momentumDown) { tags.add("MOMENTUM-"); bearishEvidence++ }
            }
            if (StrategyModule.SUPPORT_RESISTANCE in enabledModules) {
                val support = rollingLow + (rollingHigh - rollingLow) * 0.18f
                val resistance = rollingHigh - (rollingHigh - rollingLow) * 0.18f
                if (kotlin.math.abs(c2.close - support) <= c2.atr.coerceAtLeast(0.000001f) * 0.25f) tags.add("SUPPORT")
                if (kotlin.math.abs(c2.close - resistance) <= c2.atr.coerceAtLeast(0.000001f) * 0.25f) tags.add("RESIST")
            }
            if (StrategyModule.TRENDLINE in enabledModules) {
                if (c2.close > c0.close) tags.add("TREND+")
                else if (c2.close < c0.close) tags.add("TREND-")
            }
            if (StrategyModule.ROLLING_24H_HL in enabledModules) {
                val prefixHigh = rawCandles.subList(0, i + 1).maxOf { it.high }
                val prefixLow = rawCandles.subList(0, i + 1).minOf { it.low }
                if (c2.high >= prefixHigh) tags.add("WINDOW HIGH")
                if (c2.low <= prefixLow) tags.add("WINDOW LOW")
            }
            if (StrategyModule.SESSION_HL_FORECAST in enabledModules && c2.atr > 0f) {
                if (c2.high >= c2.close + c2.atr * 1.8f) tags.add("SESSION HIGH TEST")
                if (c2.low <= c2.close - c2.atr * 1.8f) tags.add("SESSION LOW TEST")
            }

            // Point-in-time order-book and cross-market snapshots belong only to the latest candle.
            if (i == rawCandles.lastIndex) {
                if (StrategyModule.MTF_CONFLUENCE in enabledModules && intel.mtfAlignment != "n/a") tags.add("MTF " + intel.mtfAlignment)
                if (StrategyModule.SMT_DIVERGENCE in enabledModules && intel.smtDivergenceStatus != "n/a" && !intel.smtDivergenceStatus.contains("loading", true)) tags.add("SMT " + intel.smtDivergenceStatus)
                if (StrategyModule.ORDERBOOK_IMBALANCE in enabledModules) {
                    tags.add("BOOK " + "%.1f".format(java.util.Locale.US, intel.orderBookImbalancePct) + "%")
                    if (intel.orderBookImbalancePct > 10f) { bullishEvidence++; bullScore += 15 }
                    if (intel.orderBookImbalancePct < -10f) { bearishEvidence++; bearScore += 15 }
                }
                if (StrategyModule.FUNDING_RATE in enabledModules) tags.add("FUNDING " + "%.4f".format(java.util.Locale.US, intel.fundingRatePct) + "%")
                if (StrategyModule.CROSS_EXCHANGE_PRESSURE in enabledModules && intel.crossExchangeDelta != "n/a") tags.add("XEX " + intel.crossExchangeDelta)
                if (StrategyModule.CORRELATED_MARKET in enabledModules) tags.add("CORR " + "%.2f".format(java.util.Locale.US, intel.correlationScore))
                if (EngineSuite.LIQ_INTEL in activeEngines) tags.add("LIQ INTEL")
            }

            if (bullishFvg && EngineSuite.LIQUIDITY_FVG in activeEngines) tags.add("LIQ-FVG+")
            if (bearishFvg && EngineSuite.LIQUIDITY_FVG in activeEngines) tags.add("LIQ-FVG-")
            if ((sweptLow || sweptHigh || brokeUp || brokeDown) && EngineSuite.SMC_PRO in activeEngines) tags.add("SMC PRO")
            if (EngineSuite.GAINZ_V2 in activeEngines && max(bullScore, bearScore) >= 65) tags.add("GAINZ V2")
            if (EngineSuite.GAINZ_ALPHA in activeEngines && max(bullScore, bearScore) >= 80) tags.add("ALPHA")
            if (EngineSuite.GAINZ_ALPHA in activeEngines && bullScore >= 80) bullishEvidence += 2
            if (EngineSuite.GAINZ_ALPHA in activeEngines && bearScore >= 80) bearishEvidence += 2

            val signal = when {
                EngineSuite.GAINZ_ALPHA in activeEngines && bullScore >= 80 -> TradeSignalType.ALPHA_BUY
                EngineSuite.GAINZ_ALPHA in activeEngines && bearScore >= 80 -> TradeSignalType.ALPHA_SELL
                EngineSuite.GAINZ_V2 in activeEngines && bullScore >= 65 -> TradeSignalType.BUY
                EngineSuite.GAINZ_V2 in activeEngines && bearScore >= 65 -> TradeSignalType.SELL
                EngineSuite.LIQUIDITY_FVG in activeEngines && sweptLow -> TradeSignalType.LIQ_SWEEP_LONG
                EngineSuite.LIQUIDITY_FVG in activeEngines && sweptHigh -> TradeSignalType.LIQ_SWEEP_SHORT
                else -> TradeSignalType.NONE
            }

            enriched[i] = c2.copy(
                signal = signal,
                confidenceScore = max(bullScore, bearScore).coerceAtMost(99),
                strategyTags = tags.distinct(),
                bullishScore = (bullScore + bullishEvidence * 3).coerceAtMost(99),
                bearishScore = (bearScore + bearishEvidence * 3).coerceAtMost(99)
            )
        }

        val supports = if (StrategyModule.SUPPORT_RESISTANCE in enabledModules) listOf(rollingLow + (rollingHigh - rollingLow) * 0.18f) else emptyList()
        val resistances = if (StrategyModule.SUPPORT_RESISTANCE in enabledModules) listOf(rollingHigh - (rollingHigh - rollingLow) * 0.18f) else emptyList()

        return EngineOutput(
            analyzedCandles = enriched,
            fvgAndObZones = zones,
            structureLines = structureLines,
            supportLevels = supports,
            resistanceLevels = resistances,
            rolling24hHigh = rollingHigh,
            rolling24hLow = rollingLow
        )
    }
}
