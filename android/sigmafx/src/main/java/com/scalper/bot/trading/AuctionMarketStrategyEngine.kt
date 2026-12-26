package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class AuctionIndicatorId { VOLUME_PROFILE_POC, VOLUME_PROFILE_VAH, VOLUME_PROFILE_VAL, HVN_NEAREST, LVN_NEAREST, PRIOR_DAY_HIGH, PRIOR_DAY_LOW }
data class AuctionMarketSnapshot(val indicators: Map<AuctionIndicatorId, Double>, val signals: List<StrategySignal>, val profileMethod: String, val warnings: List<String>)

/**
 * Auction/ICT/Wyckoff confluence from OHLCV. Volume-at-price is an estimate, not trade-print volume.
 * Previous UTC-day levels are only labelled as such when at least 90% of the expected day's bars are present.
 */
object AuctionMarketStrategyEngine {
    private const val DAY_MS = 86_400_000L

    fun evaluate(candles: List<MarketCandle>): AuctionMarketSnapshot {
        val data = candles.takeLast(600)
        if (data.size < 55 || data.any { !it.isValid() }) {
            return AuctionMarketSnapshot(emptyMap(), emptyList(), "unavailable", listOf("Need 55 valid OHLCV candles"))
        }

        // Volume profile uses a bounded recent window; older bars remain available for complete prior-day levels.
        val profileBars = data.takeLast(250)
        val lo = profileBars.minOf { it.low }
        val hi = profileBars.maxOf { it.high }
        val bins = 48
        val step = ((hi - lo) / bins).coerceAtLeast(profileBars.last().close * 1e-8)
        val volume = DoubleArray(bins)
        profileBars.forEach { bar ->
            val typical = (bar.high + bar.low + bar.close) / 3.0
            volume[(((typical - lo) / step).toInt()).coerceIn(0, bins - 1)] += bar.volume
        }
        val total = volume.sum()
        if (!total.isFinite() || total <= 0.0) {
            return AuctionMarketSnapshot(emptyMap(), emptyList(), "unavailable", listOf("No positive volume"))
        }
        val pocI = volume.indices.maxByOrNull { volume[it] } ?: bins / 2
        var left = pocI
        var right = pocI
        var accumulated = volume[pocI]
        val target = total * .70
        while (accumulated < target && (left > 0 || right < bins - 1)) {
            val lv = if (left > 0) volume[left - 1] else -1.0
            val rv = if (right < bins - 1) volume[right + 1] else -1.0
            if (rv > lv) { right++; accumulated += volume[right] }
            else if (left > 0) { left--; accumulated += volume[left] }
            else { right++; accumulated += volume[right] }
        }
        fun px(i: Int) = lo + (i + .5) * step
        val poc = px(pocI)
        val valPx = lo + left * step
        val vahPx = lo + (right + 1) * step
        val avg = total / bins
        val last = data.last()
        val hvn = volume.indices.filter { i ->
            volume[i] >= avg * 1.5 && (i == 0 || volume[i] >= volume[i - 1]) &&
                (i == bins - 1 || volume[i] >= volume[i + 1])
        }.minByOrNull { abs(px(it) - last.close) }?.let(::px) ?: poc
        val lvn = volume.indices.filter { i ->
            volume[i] <= avg * .45 && (i == 0 || volume[i] <= volume[i - 1]) &&
                (i == bins - 1 || volume[i] <= volume[i + 1])
        }.minByOrNull { abs(px(it) - last.close) }?.let(::px) ?: poc

        // Infer candle interval and reject partial previous-day windows instead of mislabelling them as PDH/PDL.
        val intervals = data.zipWithNext().map { (a, b) -> b.openTime - a.openTime }.filter { it > 0 }.sorted()
        val medianInterval = intervals.getOrNull(intervals.size / 2) ?: 0L
        val expectedDailyBars = if (medianInterval > 0) ceil(DAY_MS.toDouble() / medianInterval).toInt() else Int.MAX_VALUE
        val currentDay = Math.floorDiv(last.openTime, DAY_MS)
        val priorDayBars = data.filter { Math.floorDiv(it.openTime, DAY_MS) == currentDay - 1 }
        val priorDayComplete = expectedDailyBars != Int.MAX_VALUE &&
            priorDayBars.size >= ceil(expectedDailyBars * .90).toInt()
        val pdh = if (priorDayComplete) priorDayBars.maxOfOrNull { it.high } else null
        val pdl = if (priorDayComplete) priorDayBars.minOfOrNull { it.low } else null
        val levelHigh = pdh ?: data.dropLast(1).takeLast(48).maxOf { it.high }
        val levelLow = pdl ?: data.dropLast(1).takeLast(48).minOf { it.low }

        val prior = data.dropLast(1).takeLast(20)
        val swingHigh = prior.maxOf { it.high }
        val swingLow = prior.minOf { it.low }
        val candleRange = (last.high - last.low).coerceAtLeast(last.close * 1e-8)
        val lowerWick = min(last.open, last.close) - last.low
        val upperWick = last.high - max(last.open, last.close)
        val lowerWickRatio = lowerWick / candleRange
        val upperWickRatio = upperWick / candleRange
        val volMean = prior.map { it.volume }.average().coerceAtLeast(1e-12)
        val volRatio = last.volume / volMean

        // ICT liquidity raid: trade through an extreme, then close back through it.
        val sellRaid = last.low < levelLow && last.close > levelLow
        val buyRaid = last.high > levelHigh && last.close < levelHigh
        // Wyckoff spring/upthrust proxy: range penetration, close back inside, wick and relative volume.
        val spring = last.low < swingLow && last.close > swingLow && lowerWickRatio >= .35 && volRatio >= 1.15
        val upthrust = last.high > swingHigh && last.close < swingHigh && upperWickRatio >= .35 && volRatio >= 1.15

        val profileDir = when {
            last.close > vahPx && last.close > poc -> SetupDirection.LONG
            last.close < valPx && last.close < poc -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val pocDir = when {
            last.close > poc && last.open < poc -> SetupDirection.LONG
            last.close < poc && last.open > poc -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        // An LVN/value-area location alone is not a reversal. Require a rejection candle at the edge.
        val auctionRejection = when {
            last.close < valPx && last.close < lvn && last.close > last.open && lowerWickRatio >= .35 -> SetupDirection.LONG
            last.close > vahPx && last.close > lvn && last.close < last.open && upperWickRatio >= .35 -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val levelDescription = if (priorDayComplete) "complete previous UTC day high/low" else "rolling 48-bar high/low fallback; prior UTC day incomplete"

        val signals = listOf(
            StrategySignal("volume_profile_value_area", StrategyFamily.BREAKOUT, profileDir,
                if (profileDir != SetupDirection.NEUTRAL) 68 else 0,
                "Estimated 70% value area acceptance outside POC/VAH/VAL"),
            StrategySignal("poc_reclaim_rejection", StrategyFamily.MOMENTUM, pocDir,
                if (pocDir != SetupDirection.NEUTRAL) 65 else 0,
                "POC reclaim/rejection; POC is estimated from OHLCV"),
            StrategySignal("ict_prior_day_liquidity_raid", StrategyFamily.SMART_MONEY_CONCEPTS,
                when { sellRaid -> SetupDirection.LONG; buyRaid -> SetupDirection.SHORT; else -> SetupDirection.NEUTRAL },
                if (sellRaid || buyRaid) 76 else 0,
                "Sweep and reclaim/reject of $levelDescription"),
            StrategySignal("wyckoff_spring_upthrust", StrategyFamily.SMART_MONEY_CONCEPTS,
                when { spring -> SetupDirection.LONG; upthrust -> SetupDirection.SHORT; else -> SetupDirection.NEUTRAL },
                if (spring || upthrust) 74 else 0,
                "Spring/upthrust proxy: range penetration, close back inside, wick and relative volume"),
            StrategySignal("auction_hvn_lvn_context", StrategyFamily.MEAN_REVERSION, auctionRejection,
                if (auctionRejection != SetupDirection.NEUTRAL) 60 else 0,
                "LVN/value-area edge rejection confirmed by candle direction and wick; nearest HVN=$hvn")
        )
        return AuctionMarketSnapshot(
            mapOf(
                AuctionIndicatorId.VOLUME_PROFILE_POC to poc,
                AuctionIndicatorId.VOLUME_PROFILE_VAH to vahPx,
                AuctionIndicatorId.VOLUME_PROFILE_VAL to valPx,
                AuctionIndicatorId.HVN_NEAREST to hvn,
                AuctionIndicatorId.LVN_NEAREST to lvn,
                AuctionIndicatorId.PRIOR_DAY_HIGH to levelHigh,
                AuctionIndicatorId.PRIOR_DAY_LOW to levelLow
            ),
            signals,
            "48-bin typical-price allocation proxy from latest 250 OHLCV bars; 70% value area; UTC prior-day levels only when >=90% of expected bars exist",
            if (!priorDayComplete) listOf("Previous UTC day is incomplete or absent; rolling 48-bar levels used instead") else emptyList()
        )
    }
}
