package com.scalper.bot.trading

import com.scalper.bot.data.ForexMarketUniverse
import kotlin.math.sqrt

/** Legacy compatibility shim: position capital is no longer sized from stop distance or a risk budget. */
object VolatilitySizing {
    const val REFERENCE_STOP_PCT = 0.5
    const val MIN_CAPITAL = 0.0

    /** Returns the requested capital unchanged; Bitget validates the resulting order against its live contract rules. */
    fun capital(configuredUsd: Double, stopPct: Double, maxMultiple: Double = 1.0): Double =
        configuredUsd.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
}

data class Exposure(val symbol: String, val side: String, val notionalUsd: Double)

/** Treats positions whose returns move together, in the same direction, as one bet. Pure Kotlin. */
object CorrelationGuard {
    const val THRESHOLD = 0.7
    const val MIN_SAMPLES = 30

    fun returns(closes: DoubleArray): DoubleArray =
        if (closes.size < 2) DoubleArray(0) else DoubleArray(closes.size - 1) { closes[it + 1] / closes[it] - 1.0 }

    /** Pearson correlation over the common tail, or null when there is too little data. */
    fun correlation(a: DoubleArray, b: DoubleArray): Double? {
        val n = minOf(a.size, b.size)
        if (n < MIN_SAMPLES) return null
        val x = a.copyOfRange(a.size - n, a.size)
        val y = b.copyOfRange(b.size - n, b.size)
        val mx = x.average(); val my = y.average()
        var xy = 0.0; var xx = 0.0; var yy = 0.0
        for (i in 0 until n) { val dx = x[i] - mx; val dy = y[i] - my; xy += dx * dy; xx += dx * dx; yy += dy * dy }
        return if (xx <= 0.0 || yy <= 0.0) null else xy / sqrt(xx * yy)
    }

    private fun direction(side: String) = if (side == "SHORT") -1 else 1

    /** +1 for each currency a position is long, -1 for each it is short. Empty for non-FX symbols. */
    private fun currencyExposure(e: Exposure): Map<String, Int> {
        val (base, quote) = ForexMarketUniverse.legs(e.symbol) ?: return emptyMap()
        return mapOf(base to direction(e.side), quote to -direction(e.side))
    }

    /**
     * Whether two positions are the same bet. Measured return correlation decides when there is enough data (a negative
     * correlation links opposite sides); otherwise two FX positions are linked when both are long, or both short, one currency.
     */
    fun linked(a: Exposure, b: Exposure, returns: Map<String, DoubleArray>): Boolean {
        if (a.symbol == b.symbol) return a.side == b.side
        val ra = returns[a.symbol]; val rb = returns[b.symbol]
        val c = if (ra != null && rb != null) correlation(ra, rb) else null
        if (c != null) return c * direction(a.side) * direction(b.side) >= THRESHOLD
        val other = currencyExposure(b)
        return currencyExposure(a).any { (currency, sign) -> other[currency] == sign }
    }

    /** Null when the new position fits under the same-bet group ceiling. */
    /** Correlation remains available for analysis, but correlated notional is not an order-admission ceiling. */
    fun refusal(open: List<Exposure>, next: Exposure, returns: Map<String, DoubleArray>, maxGroupNotionalUsd: Double): String? = null
}

/** Blocks entries that would join a crowded side. [rate] is the exchange funding rate as a fraction. */
object FundingFilter {
    const val CROWDED = 0.0008

    fun refusal(side: String, rate: Double?): String? {
        if (rate == null || !rate.isFinite()) return null
        return when {
            side == "LONG" && rate >= CROWDED -> "funding ${"%.4f".format(rate * 100)}% shows crowded longs"
            side == "SHORT" && rate <= -CROWDED -> "funding ${"%.4f".format(rate * 100)}% shows crowded shorts"
            else -> null
        }
    }
}

data class NewsEvent(val atMs: Long, val label: String)

/** Pauses entries around scheduled releases the user lists, and for manual pauses. Pure Kotlin. */
/**
 * Economic-event restrictions are off: scheduled releases and the calendar are still read, listed and shown to the
 * agents as context, but they no longer stop entries. Only a manual pause still holds entries back.
 * Set ENFORCED to true to restore the 30-minute release blackout.
 */
object EventPolicy {
    const val ENFORCED = false
}

object NewsBlackout {
    const val BEFORE_MS = 30 * 60_000L
    const val AFTER_MS = 30 * 60_000L

    fun active(events: List<NewsEvent>, pausedUntilMs: Long, nowMs: Long): String? {
        if (nowMs < pausedUntilMs) return "entries paused manually"
        val hit = events.firstOrNull { nowMs >= it.atMs - BEFORE_MS && nowMs <= it.atMs + AFTER_MS } ?: return null
        return "news blackout: ${hit.label}"
    }

    private val LINE = Regex("^\\s*(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2})\\s+(.+)$")

    /** One event per line, in UTC: "2026-12-10 13:30 US CPI". Unreadable lines are ignored. */
    fun parse(text: String): List<NewsEvent> = text.lines().mapNotNull { line ->
        val m = LINE.find(line) ?: return@mapNotNull null
        try {
            val at = java.time.LocalDateTime.parse("${m.groupValues[1]}T${m.groupValues[2]}").toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            NewsEvent(at, m.groupValues[3].trim())
        } catch (_: java.time.DateTimeException) {
            null
        }
    }
}

/** Takes half off at 1R and moves the stop to the entry price. */
object PartialExit {
    const val AT_R = 1.0
    const val FRACTION = 0.5

    fun due(movePct: Double, stopPct: Double, alreadyTaken: Boolean, capitalUsd: Double): Boolean =
        !alreadyTaken && stopPct > 0.0 && movePct >= stopPct * AT_R && capitalUsd * (1.0 - FRACTION) >= 0.5
}
