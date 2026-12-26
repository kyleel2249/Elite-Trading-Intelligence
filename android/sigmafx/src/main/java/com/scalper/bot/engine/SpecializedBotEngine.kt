package com.scalper.bot.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object SpecializedBotEngine {

    fun evaluate(
        bot: ScalperBotPersona,
        candles: List<CandleAnalysis>,
        intel: LiquidityIntelSnapshot,
        costProfile: ExecutionCostProfile
    ): BotDecision {
        if (candles.size < 4) {
            return BotDecision(bot, TradeSignalType.NONE, 0, "Waiting for candle history", false)
        }

        val last = candles.last()
        val prev = candles[candles.size - 2]
        val c0 = candles[candles.size - 3]
        val razorPass = costProfile.isExecutionFavorable

        return when (bot) {
            ScalperBotPersona.NYX -> {
                when {
                    intel.orderBookImbalancePct >= 20f && last.close >= last.open -> BotDecision(
                        bot, TradeSignalType.BUY, 84,
                        "Bid depth +${intel.orderBookImbalancePct}% dominating ask wall",
                        razorPass
                    )
                    intel.orderBookImbalancePct <= -20f && last.close <= last.open -> BotDecision(
                        bot, TradeSignalType.SELL, 84,
                        "Ask depth ${intel.orderBookImbalancePct}% absorbing bid flow",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 42, "Orderbook balanced (${intel.orderBookImbalancePct}%)", razorPass)
                }
            }

            ScalperBotPersona.VEGA -> {
                val sweptLow = last.low < prev.low && last.close > prev.low
                val sweptHigh = last.high > prev.high && last.close < prev.high
                when {
                    sweptLow -> BotDecision(
                        bot, TradeSignalType.LIQ_SWEEP_LONG, 88,
                        "Sell-side liquidity swept below ${prev.low}, reclaimed ${last.close}",
                        razorPass
                    )
                    sweptHigh -> BotDecision(
                        bot, TradeSignalType.SELL, 87,
                        "Buy-side liquidity swept above ${prev.high}, rejected back below",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 38, "No fresh liquidity sweep", razorPass)
                }
            }

            ScalperBotPersona.CIPHER -> {
                val bullishFvg = c0.high < last.low
                val bearishFvg = c0.low > last.high
                val bullishBos = last.close > prev.high && last.ema20 > last.ema50
                val bearishBos = last.close < prev.low && last.ema20 < last.ema50
                when {
                    bullishFvg || bullishBos -> BotDecision(
                        bot, TradeSignalType.ALPHA_BUY, 89,
                        if (bullishFvg) "Bullish FVG [${c0.high} - ${last.low}] + structure alignment" else "Bullish BOS above ${prev.high}",
                        razorPass
                    )
                    bearishFvg || bearishBos -> BotDecision(
                        bot, TradeSignalType.ALPHA_SELL, 89,
                        if (bearishFvg) "Bearish FVG [${last.high} - ${c0.low}] + structure shift" else "Bearish BOS below ${prev.low}",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 45, "Scanning SMC zones & structure", razorPass)
                }
            }

            ScalperBotPersona.RAZOR -> {
                val netStr = String.format("%.2f%%", costProfile.netEdgePct)
                val costStr = String.format("%.2f%%", costProfile.totalCostPct)
                if (razorPass) {
                    BotDecision(
                        bot, TradeSignalType.BUY, 92,
                        "Spread ${costProfile.currentSpreadPipsOrPct} OK | Costs $costStr | Net Edge $netStr",
                        true
                    )
                } else {
                    BotDecision(
                        bot, TradeSignalType.NONE, 20,
                        "Blocked: Spread ${costProfile.currentSpreadPipsOrPct} > max ${costProfile.maxAllowedSpread} or negative net edge ($netStr)",
                        false
                    )
                }
            }

            ScalperBotPersona.PULSE -> {
                val bodySize = abs(last.close - last.open)
                val avgBody = max(0.0001f, abs(prev.close - prev.open))
                val burstUp = last.close > last.open && last.rvol >= 1.5f && bodySize > avgBody * 1.4f && last.macdHist > 0f
                val burstDown = last.close < last.open && last.rvol >= 1.5f && bodySize > avgBody * 1.4f && last.macdHist < 0f
                when {
                    burstUp -> BotDecision(
                        bot, TradeSignalType.BUY, 86,
                        "Momentum burst: RVOL ${last.rvol}x + MACD+ expansion",
                        razorPass
                    )
                    burstDown -> BotDecision(
                        bot, TradeSignalType.SELL, 86,
                        "Bearish impulse: RVOL ${last.rvol}x + MACD- expansion",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 40, "Awaiting RVOL > 1.5x burst (now ${last.rvol}x)", razorPass)
                }
            }

            ScalperBotPersona.WRAITH -> {
                val upperWick = last.high - max(last.open, last.close)
                val lowerWick = min(last.open, last.close) - last.low
                val body = max(0.0001f, abs(last.close - last.open))
                val topExhaustion = last.rsi >= 70f && upperWick > body * 1.8f
                val bottomAbsorption = last.rsi <= 30f && lowerWick > body * 1.8f
                when {
                    bottomAbsorption -> BotDecision(
                        bot, TradeSignalType.LIQ_SWEEP_LONG, 85,
                        "Seller exhaustion at RSI ${last.rsi} with heavy lower wick absorption",
                        razorPass
                    )
                    topExhaustion -> BotDecision(
                        bot, TradeSignalType.SELL, 85,
                        "Buyer exhaustion at RSI ${last.rsi} with upper wick rejection",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 44, "No extreme exhaustion (RSI ${last.rsi})", razorPass)
                }
            }

            ScalperBotPersona.VECTOR -> {
                val breakoutLong = prev.close > c0.high && last.low <= c0.high && last.close > c0.high
                val breakoutShort = prev.close < c0.low && last.high >= c0.low && last.close < c0.low
                when {
                    breakoutLong -> BotDecision(
                        bot, TradeSignalType.ALPHA_BUY, 87,
                        "Clean breakout & retest held above ${c0.high}",
                        razorPass
                    )
                    breakoutShort -> BotDecision(
                        bot, TradeSignalType.ALPHA_SELL, 87,
                        "Clean breakdown & retest rejected below ${c0.low}",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 41, "Monitoring breakout/retest levels", razorPass)
                }
            }

            ScalperBotPersona.SHADE -> {
                val overextendedAbove = last.close > last.vwap * 1.003f && last.rsi > 65f
                val overextendedBelow = last.close < last.vwap * 0.997f && last.rsi < 35f
                when {
                    overextendedBelow -> BotDecision(
                        bot, TradeSignalType.BUY, 82,
                        "Stretched below VWAP (${last.vwap}) & RSI ${last.rsi} — reverting to mean",
                        razorPass
                    )
                    overextendedAbove -> BotDecision(
                        bot, TradeSignalType.SELL, 82,
                        "Stretched above VWAP (${last.vwap}) & RSI ${last.rsi} — reverting to VWAP",
                        razorPass
                    )
                    else -> BotDecision(bot, TradeSignalType.NONE, 47, "Price near VWAP equilibrium (${last.vwap})", razorPass)
                }
            }
        }
    }
}
