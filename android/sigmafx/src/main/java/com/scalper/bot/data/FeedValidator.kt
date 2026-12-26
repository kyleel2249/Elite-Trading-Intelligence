package com.scalper.bot.data

/**
 * A market feed must be proven good before an agent may use it. Pure Kotlin. Every rejection carries a specific reason so a
 * missing or broken feed is reported as a DATA problem, never as "no trading opportunity".
 */
object FeedValidator {
    data class Verdict(val ok: Boolean, val reason: String = "")

    /** Keeps only candles that have closed, so an agent never trades a forming bar. */
    fun closed(candles: List<Kline>, barMs: Long, nowMs: Long): List<Kline> = candles.filter { it.t + barMs <= nowMs }

    /**
     * Candles must be finite, positive, strictly ordered, internally consistent, long enough and fresh. Freshness is counted
     * in whole bars ([maxStaleBars]) so a normal weekend closure is judged the same way every time.
     */
    fun validate(candles: List<Kline>, barMs: Long, minBars: Int, nowMs: Long, maxStaleBars: Int = 3): Verdict {
        if (candles.isEmpty()) return Verdict(false, "no_candles")
        var previous = Long.MIN_VALUE
        for (c in candles) {
            if (!(c.o.isFinite() && c.h.isFinite() && c.l.isFinite() && c.c.isFinite())) return Verdict(false, "non_numeric_candle")
            if (!(c.o > 0.0 && c.h > 0.0 && c.l > 0.0 && c.c > 0.0)) return Verdict(false, "non_positive_price")
            if (c.h < maxOf(c.o, c.c, c.l) || c.l > minOf(c.o, c.c, c.h)) return Verdict(false, "inconsistent_ohlc")
            if (c.t <= previous) return Verdict(false, "unordered_or_duplicate_timestamps")
            previous = c.t
        }
        if (candles.size < minBars) return Verdict(false, "insufficient_history")
        if (nowMs - candles.last().t > (maxStaleBars + 1) * barMs) return Verdict(false, "stale_feed")
        return Verdict(true)
    }

    /** True when both series end on the same bar, so a cross-rate can be built from them. */
    fun newestAligned(a: List<Kline>, b: List<Kline>): Boolean = a.isNotEmpty() && b.isNotEmpty() && a.last().t == b.last().t
}
