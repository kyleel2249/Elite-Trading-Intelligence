package com.scalper.bot.desk

import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max

enum class MarketRegime { TRENDING, RANGING, VOLATILE, LOW_LIQUIDITY, UNKNOWN }

data class RegimeReading(
    val regime: MarketRegime,
    /** Kaufman efficiency ratio over [RegimeDetector.WINDOW] closes: 1 = straight line, 0 = pure chop. */
    val efficiency: Double,
    /** Recent average true range divided by the longer-run average true range. */
    val volatilityRatio: Double,
    /** Recent average volume divided by the longer-run median volume. */
    val liquidityRatio: Double,
    val reason: String
)

/**
 * Classifies the market from candles only. The thresholds are fixed, documented heuristics (they are not tuned by the lab),
 * checked in a fixed order: thin volume first, then a volatility spike, then trend versus range.
 */
object RegimeDetector {
    const val WINDOW = 48
    const val TRENDING_EFFICIENCY = 0.30
    const val VOLATILE_RATIO = 1.8
    const val LOW_LIQUIDITY_RATIO = 0.35
    private const val SHORT = 14
    private const val LONG = 120

    fun detect(s: Series, end: Int = s.size): RegimeReading {
        val n = minOf(end, s.size)
        val needed = WINDOW + SHORT + 6
        if (n < needed) return RegimeReading(MarketRegime.UNKNOWN, 0.0, 0.0, 0.0, "Needs $needed candles, have $n")

        var path = 0.0
        for (i in n - WINDOW until n) path += abs(s.c[i] - s.c[i - 1])
        val net = abs(s.c[n - 1] - s.c[n - 1 - WINDOW])
        val efficiency = if (path > 0.0) net / path else 0.0

        fun tr(i: Int): Double = max(s.h[i] - s.l[i], max(abs(s.h[i] - s.c[i - 1]), abs(s.l[i] - s.c[i - 1])))
        val longStart = max(1, n - LONG)
        var shortAtr = 0.0
        for (i in n - SHORT until n) shortAtr += tr(i)
        shortAtr /= SHORT
        var longAtr = 0.0
        for (i in longStart until n) longAtr += tr(i)
        longAtr /= (n - longStart)
        val volatilityRatio = if (longAtr > 0.0) shortAtr / longAtr else 1.0

        var shortVol = 0.0
        for (i in n - SHORT until n) shortVol += s.v[i]
        shortVol /= SHORT
        val sorted = (longStart until n).map { s.v[it] }.sorted()
        val median = sorted[sorted.size / 2]
        val liquidityRatio = if (median > 0.0) shortVol / median else 0.0

        val regime: MarketRegime
        val reason: String
        when {
            liquidityRatio < LOW_LIQUIDITY_RATIO -> {
                regime = MarketRegime.LOW_LIQUIDITY
                reason = "Recent volume is ${pct(liquidityRatio)} of normal"
            }
            volatilityRatio > VOLATILE_RATIO -> {
                regime = MarketRegime.VOLATILE
                reason = "Recent range is ${fmt(volatilityRatio)}x the longer-run average"
            }
            efficiency >= TRENDING_EFFICIENCY -> {
                regime = MarketRegime.TRENDING
                reason = "Price travelled efficiently (ratio ${fmt(efficiency)})"
            }
            else -> {
                regime = MarketRegime.RANGING
                reason = "Price is chopping (efficiency ratio ${fmt(efficiency)})"
            }
        }
        return RegimeReading(regime, efficiency, volatilityRatio, liquidityRatio, reason)
    }

    private fun fmt(d: Double) = String.format(java.util.Locale.US, "%.2f", d)
    private fun pct(d: Double) = String.format(java.util.Locale.US, "%.0f%%", d * 100.0)
}
