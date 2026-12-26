package com.scalper.bot.engine

import kotlin.math.abs

object AlphaAgentEngine {
    /** ATR multiple of the window average above which Solstice vetoes every new trade. */
    private const val EMERGENCY_ATR_MULTIPLE = 2.5f

    fun detectRegime(candles: List<CandleAnalysis>): MarketRegime {
        if (candles.size < 4) return MarketRegime.RANGE_COMPRESSION
        val last = candles.last()
        val avgAtr = candles.map { it.atr }.average().toFloat().coerceAtLeast(0.0001f)
        val emaSpreadPct = abs(last.ema20 - last.ema50) / last.close.coerceAtLeast(0.0001f)

        return when {
            last.atr > avgAtr * 1.45f -> MarketRegime.HIGH_VOLATILITY_CHOP
            emaSpreadPct >= 0.0015f && last.rvol >= 1.25f -> MarketRegime.TRENDING_EXPANSION
            last.rvol < 0.75f -> MarketRegime.LOW_LIQUIDITY_QUIET
            else -> MarketRegime.RANGE_COMPRESSION
        }
    }

    fun evaluate(
        agent: AlphaAgentPersona,
        candles: List<CandleAnalysis>,
        intel: LiquidityIntelSnapshot,
        openingRange: SessionOpeningRange,
        eventContext: EconomicEventContext,
        riskContext: PositionRiskContext
    ): AlphaAgentDecision {
        val regime = detectRegime(candles)
        if (candles.size < 4) {
            return AlphaAgentDecision(
                agent = agent,
                signal = TradeSignalType.NONE,
                confidence = 0,
                regime = regime,
                reason = "Collecting candle bars for evaluation",
                executionApproved = false
            )
        }

        val last = candles.last()
        val prev = candles[candles.size - 2]
        val riskOk = riskContext.isWithinRiskLimits
        val eventOk = !eventContext.isHighRiskWindow

        return when (agent) {
            AlphaAgentPersona.ATLAS -> {
                val bullStructure = last.close > prev.high && last.ema20 > last.ema50 && intel.mtfAlignment.contains("↑")
                val bearStructure = last.close < prev.low && last.ema20 < last.ema50 && intel.mtfAlignment.contains("↓")
                when {
                    bullStructure -> AlphaAgentDecision(
                        agent, TradeSignalType.ALPHA_BUY, 88, regime,
                        "HTF/LTF structure aligned bullish (${intel.mtfAlignment})",
                        riskOk && eventOk
                    )
                    bearStructure -> AlphaAgentDecision(
                        agent, TradeSignalType.ALPHA_SELL, 88, regime,
                        "HTF/LTF structure aligned bearish (${intel.mtfAlignment})",
                        riskOk && eventOk
                    )
                    else -> AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 46, regime,
                        "Awaiting multi-TF structure alignment (${intel.mtfAlignment})",
                        riskOk && eventOk
                    )
                }
            }

            AlphaAgentPersona.LYRA -> {
                val orbBreakLong = last.close > openingRange.rangeHigh && prev.close <= openingRange.rangeHigh
                val orbBreakShort = last.close < openingRange.rangeLow && prev.close >= openingRange.rangeLow
                when {
                    orbBreakLong -> AlphaAgentDecision(
                        agent, TradeSignalType.BUY, 86, regime,
                        "${openingRange.sessionName} ORB breakout above ${openingRange.rangeHigh}",
                        riskOk && eventOk
                    )
                    orbBreakShort -> AlphaAgentDecision(
                        agent, TradeSignalType.SELL, 86, regime,
                        "${openingRange.sessionName} ORB breakdown below ${openingRange.rangeLow}",
                        riskOk && eventOk
                    )
                    else -> AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 44, regime,
                        "${openingRange.sessionName} range [${openingRange.rangeLow} - ${openingRange.rangeHigh}] holding",
                        riskOk && eventOk
                    )
                }
            }

            AlphaAgentPersona.KESTREL -> {
                val trendLong = last.close > last.vwap && last.ema20 > last.ema50 && last.close > last.open
                val trendShort = last.close < last.vwap && last.ema20 < last.ema50 && last.close < last.open
                when {
                    trendLong -> AlphaAgentDecision(
                        agent, TradeSignalType.BUY, 85, regime,
                        "Above VWAP (${last.vwap}) with EMA20 > EMA50 trend bias",
                        riskOk && eventOk
                    )
                    trendShort -> AlphaAgentDecision(
                        agent, TradeSignalType.SELL, 85, regime,
                        "Below VWAP (${last.vwap}) with EMA20 < EMA50 trend bias",
                        riskOk && eventOk
                    )
                    else -> AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 45, regime,
                        "Mixed VWAP (${last.vwap}) & EMA20/50 trend state",
                        riskOk && eventOk
                    )
                }
            }

            AlphaAgentPersona.MORPHEUS -> {
                val bullishReversal = last.rsi <= 30f && last.stochRsiK <= 20f && last.close > last.open
                val bearishReversal = last.rsi >= 70f && last.stochRsiK >= 80f && last.close < last.open
                when {
                    bullishReversal -> AlphaAgentDecision(
                        agent, TradeSignalType.LIQ_SWEEP_LONG, 87, regime,
                        "Exhaustion reversal long: RSI ${last.rsi}, StochRSI ${last.stochRsiK}",
                        riskOk && eventOk
                    )
                    bearishReversal -> AlphaAgentDecision(
                        agent, TradeSignalType.SELL, 87, regime,
                        "Exhaustion reversal short: RSI ${last.rsi}, StochRSI ${last.stochRsiK}",
                        riskOk && eventOk
                    )
                    else -> AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 41, regime,
                        "No overbought/oversold exhaustion trigger (RSI ${last.rsi})",
                        riskOk && eventOk
                    )
                }
            }

            AlphaAgentPersona.ORACLE -> {
                if (eventContext.isHighRiskWindow) {
                    AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 15, regime,
                        "Event Lock: ${eventContext.eventTitle} in ${eventContext.minutesToNextHighImpactEvent}m (window ${eventContext.blackoutWindowMinutes}m)",
                        false
                    )
                } else {
                    AlphaAgentDecision(
                        agent, TradeSignalType.BUY, 90, regime,
                        "Clear calendar: Next event (${eventContext.eventTitle}) in ${eventContext.minutesToNextHighImpactEvent}m",
                        riskOk
                    )
                }
            }

            AlphaAgentPersona.TITAN -> {
                // Risk and market-regime classification: classifies the regime, then confirms the risk budget allows trading.
                val suitable = regime == MarketRegime.TRENDING_EXPANSION || regime == MarketRegime.RANGE_COMPRESSION
                val slots = "Open ${riskContext.currentOpenPositions}"
                AlphaAgentDecision(
                    agent,
                    if (suitable && regime == MarketRegime.TRENDING_EXPANSION) TradeSignalType.BUY else TradeSignalType.NONE,
                    if (suitable) 84 else 35,
                    regime,
                    "Regime ${regime.name}: ${if (suitable) "Suitable for automated trading" else "Stand down during chop/low liquidity"} | $slots",
                    suitable && riskOk && eventOk
                )
            }

            AlphaAgentPersona.SOLSTICE -> {
                // Independent risk monitor: re-checks the risk limits itself and holds an emergency veto,
                // including an extreme-volatility halt that does not depend on any other agent.
                val avgAtr = candles.map { it.atr }.average().toFloat().coerceAtLeast(0.0001f)
                val extremeVolatility = last.atr > avgAtr * EMERGENCY_ATR_MULTIPLE
                val pnlStr = String.format(java.util.Locale.US, "%+.2f%%", riskContext.dailyRealizedPnlPct)
                val halted = !riskOk || extremeVolatility
                if (halted) {
                    AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 15, regime,
                        "Emergency veto: ${if (extremeVolatility) "extreme volatility (ATR ${last.atr} vs average $avgAtr)" else "risk limits breached"} | " +
                            "Open ${riskContext.currentOpenPositions} | Daily PnL $pnlStr",
                        false
                    )
                } else {
                    AlphaAgentDecision(
                        agent, TradeSignalType.BUY, 91, regime,
                        "Risk monitor clear: Open ${riskContext.currentOpenPositions} | Daily PnL $pnlStr",
                        eventOk
                    )
                }
            }

            AlphaAgentPersona.MERIDIAN -> {
                val strongCorr = abs(intel.correlationScore) >= 0.7f
                val bullConfirm = strongCorr && intel.orderBookImbalancePct > 10f && last.close > last.vwap
                val bearConfirm = strongCorr && intel.orderBookImbalancePct < -10f && last.close < last.vwap
                when {
                    bullConfirm -> AlphaAgentDecision(
                        agent, TradeSignalType.ALPHA_BUY, 86, regime,
                        "Confirmed by ${intel.smtDivergenceStatus} (corr ${intel.correlationScore})",
                        riskOk && eventOk
                    )
                    bearConfirm -> AlphaAgentDecision(
                        agent, TradeSignalType.ALPHA_SELL, 86, regime,
                        "Bearish peer confirmation (${intel.crossExchangeDelta})",
                        riskOk && eventOk
                    )
                    else -> AlphaAgentDecision(
                        agent, TradeSignalType.NONE, 48, regime,
                        "Awaiting cross-market confirmation (corr ${intel.correlationScore})",
                        riskOk && eventOk
                    )
                }
            }
        }
    }
}
