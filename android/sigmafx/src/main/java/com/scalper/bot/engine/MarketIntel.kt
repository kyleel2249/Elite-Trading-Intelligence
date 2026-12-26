package com.scalper.bot.engine

import com.scalper.bot.data.Kline
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Pure helpers that derive the Liquidity-Intelligence HUD values from real klines / quotes. */
object MarketIntel {
    /** The perpetual's premium or discount to Bitget's own index price; "n/a" when either side is missing. */
    fun perpBasis(last: Double?, index: Double?): String =
        if (last == null || index == null || last <= 0.0 || index <= 0.0) "n/a"
        else String.format(java.util.Locale.US, "Basis %+.3f%% vs index", (last / index - 1.0) * 100.0)

    /** Pearson correlation of simple returns over the overlapping tail; null when there is too little data. */
    fun returnCorrelation(a: List<Kline>, b: List<Kline>): Double? {
        val n = min(a.size, b.size)
        if (n < 8) return null
        val ra = returns(a.takeLast(n)); val rb = returns(b.takeLast(n))
        val ma = ra.average(); val mb = rb.average()
        var cov = 0.0; var va = 0.0; var vb = 0.0
        for (i in ra.indices) { cov += (ra[i] - ma) * (rb[i] - mb); va += (ra[i] - ma) * (ra[i] - ma); vb += (rb[i] - mb) * (rb[i] - mb) }
        val den = sqrt(va * vb)
        return if (den < 1e-18) null else (cov / den).coerceIn(-1.0, 1.0)
    }

    private fun returns(k: List<Kline>): List<Double> =
        (1 until k.size).map { if (k[it - 1].c != 0.0) k[it].c / k[it - 1].c - 1.0 else 0.0 }

    /**
     * Smart-money-divergence over the last [lookback] candles: one market sweeps its prior extreme while the reference
     * does not (bearish at highs / bullish at lows). Returns a plain label.
     */
    fun smtDivergence(primary: List<Kline>, reference: List<Kline>, primaryName: String, refName: String, lookback: Int = 20): String {
        val n = min(min(primary.size, reference.size), lookback)
        if (n < 6) return "SMT: insufficient data"
        val p = primary.takeLast(n); val r = reference.takeLast(n)
        val pHigh = p.last().h >= p.dropLast(1).maxOf { it.h }
        val rHigh = r.last().h >= r.dropLast(1).maxOf { it.h }
        val pLow = p.last().l <= p.dropLast(1).minOf { it.l }
        val rLow = r.last().l <= r.dropLast(1).minOf { it.l }
        return when {
            pHigh && !rHigh -> "Bearish SMT ($primaryName high not confirmed by $refName)"
            !pHigh && rHigh -> "Bearish SMT ($refName high not confirmed by $primaryName)"
            pLow && !rLow -> "Bullish SMT ($primaryName low not confirmed by $refName)"
            !pLow && rLow -> "Bullish SMT ($refName low not confirmed by $primaryName)"
            else -> "No SMT divergence ($primaryName / $refName)"
        }
    }

    /** Trend direction of the latest candle: +1 up (EMA20 > EMA50), -1 down, 0 flat/unknown. */
    fun trendOf(candles: List<CandleAnalysis>): Int {
        val c = candles.lastOrNull() ?: return 0
        return when { c.ema20 > c.ema50 -> 1; c.ema20 < c.ema50 -> -1; else -> 0 }
    }

    /** "1m↑ 5m↓ 15m↑ (67%)": share of timeframes agreeing with the majority direction. */
    fun mtfAlignment(trends: List<Pair<String, Int>>): String {
        if (trends.isEmpty()) return "n/a"
        val up = trends.count { it.second > 0 }; val down = trends.count { it.second < 0 }
        val pct = (max(up, down) * 100.0 / trends.size).roundToInt()
        val arrows = trends.joinToString(" ") { (tf, t) -> tf + (if (t > 0) "↑" else if (t < 0) "↓" else "→") }
        return "$arrows ($pct%)"
    }
}
