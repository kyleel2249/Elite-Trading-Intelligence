package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.max

data class InstitutionalTradePlan(
    val targetPrice: Double,
    val stopPrice: Double,
    val tpPercent: Double,
    val slPercent: Double,
    val rewardRisk: Double,
    val targetSource: String,
    val stopSource: String
)

data class InstitutionalTargetPlanResult(
    val plan: InstitutionalTradePlan?,
    val reason: String
)

/**
 * Converts liquidity/value-area levels into executable percentage protection values for the existing order router.
 * Targets are the nearest opposing liquidity/auction level that still provides the minimum R multiple.
 * Stops sit beyond the recent 20-bar swing with an ATR buffer. If no structurally valid plan exists, no auto order is sent.
 */
object InstitutionalTargetPlanner {
    fun plan(
        candles: List<MarketCandle>,
        auction: AuctionMarketSnapshot,
        direction: SetupDirection,
        entryPrice: Double,
        maxStopLossPercent: Double = 2.5,
        minRewardToRisk: Double = 1.2
    ): InstitutionalTargetPlanResult {
        val data = candles.takeLast(600)
        if (direction == SetupDirection.NEUTRAL) return fail("No directional setup to plan")
        if (!entryPrice.isFinite() || entryPrice <= 0.0) return fail("Entry price is invalid")
        if (!maxStopLossPercent.isFinite() || maxStopLossPercent <= 0.0 ||
            !minRewardToRisk.isFinite() || minRewardToRisk < 1.0) return fail("Target planner risk limits are invalid")
        if (data.size < 55 || data.any { !it.isValid() }) return fail("Need at least 55 valid candles for structural protection")

        val ranges = data.zipWithNext().map { (previous, current) ->
            max(current.high - current.low, max(abs(current.high - previous.close), abs(current.low - previous.close)))
        }
        val atr = ranges.takeLast(14).average()
        if (!atr.isFinite() || atr <= 0.0) return fail("ATR buffer cannot be calculated")
        val buffer = max(atr * 0.15, entryPrice * 0.0002)
        val swing = data.takeLast(20)
        val stopPrice: Double
        val stopSource: String
        if (direction == SetupDirection.LONG) {
            stopPrice = swing.minOf { it.low } - buffer
            stopSource = "20-bar swing low minus 0.15 ATR buffer"
            if (stopPrice <= 0.0 || stopPrice >= entryPrice) return fail("Long structural stop is not below entry")
        } else {
            stopPrice = swing.maxOf { it.high } + buffer
            stopSource = "20-bar swing high plus 0.15 ATR buffer"
            if (stopPrice <= entryPrice) return fail("Short structural stop is not above entry")
        }
        val riskDistance = abs(entryPrice - stopPrice)
        val slPercent = riskDistance / entryPrice * 100.0
        if (!slPercent.isFinite() || slPercent <= 0.0 || slPercent > maxStopLossPercent) {
            return fail("Structural stop distance ${fmt(slPercent)}% exceeds ${fmt(maxStopLossPercent)}% risk cap")
        }

        val priorHighLabel = if (auction.warnings.isEmpty()) "previous UTC-day high" else "rolling 48-bar high fallback"
        val priorLowLabel = if (auction.warnings.isEmpty()) "previous UTC-day low" else "rolling 48-bar low fallback"
        val candidates = if (direction == SetupDirection.LONG) {
            listOfNotNull(
                auction.indicators[AuctionIndicatorId.PRIOR_DAY_HIGH]?.let { it to priorHighLabel },
                auction.indicators[AuctionIndicatorId.VOLUME_PROFILE_VAH]?.let { it to "VAH" },
                auction.indicators[AuctionIndicatorId.HVN_NEAREST]?.let { it to "nearest HVN" },
                auction.indicators[AuctionIndicatorId.VOLUME_PROFILE_POC]?.let { it to "POC" },
                swing.maxOf { it.high }.let { it to "20-bar swing high" }
            ).filter { it.first > entryPrice }
                .distinctBy { it.first }
                .sortedBy { it.first - entryPrice }
        } else {
            listOfNotNull(
                auction.indicators[AuctionIndicatorId.PRIOR_DAY_LOW]?.let { it to priorLowLabel },
                auction.indicators[AuctionIndicatorId.VOLUME_PROFILE_VAL]?.let { it to "VAL" },
                auction.indicators[AuctionIndicatorId.LVN_NEAREST]?.let { it to "nearest LVN" },
                auction.indicators[AuctionIndicatorId.VOLUME_PROFILE_POC]?.let { it to "POC" },
                swing.minOf { it.low }.let { it to "20-bar swing low" }
            ).filter { it.first < entryPrice }
                .distinctBy { it.first }
                .sortedByDescending { it.first }
        }
        val chosen = candidates.firstOrNull { (target, _) ->
            abs(target - entryPrice) / riskDistance >= minRewardToRisk
        } ?: return fail("No opposing liquidity/auction level offers at least ${fmt(minRewardToRisk)}R")

        val targetPrice = chosen.first
        val rewardDistance = abs(targetPrice - entryPrice)
        val tpPercent = rewardDistance / entryPrice * 100.0
        val rr = rewardDistance / riskDistance
        if (!tpPercent.isFinite() || tpPercent <= 0.0 || !rr.isFinite() || rr < minRewardToRisk) {
            return fail("Calculated target is invalid")
        }
        return InstitutionalTargetPlanResult(
            InstitutionalTradePlan(
                targetPrice = targetPrice,
                stopPrice = stopPrice,
                tpPercent = tpPercent,
                slPercent = slPercent,
                rewardRisk = rr,
                targetSource = chosen.second,
                stopSource = stopSource
            ),
            "Target ${chosen.second} at ${fmt(targetPrice)}; stop ${stopSource} at ${fmt(stopPrice)}; RR=${fmt(rr)}"
        )
    }

    private fun fail(reason: String) = InstitutionalTargetPlanResult(null, reason)
    private fun fmt(value: Double) = String.format(java.util.Locale.US, "%.4f", value)
}
