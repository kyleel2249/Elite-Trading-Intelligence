package com.scalper.bot.agents

import com.scalper.bot.trading.SetupDirection

/** One timeframe's candle-intelligence reading. [known] is false when there was too little history to classify it. */
data class TimeframeReading(val label: String, val direction: SetupDirection, val score: Int, val known: Boolean = true)

/** One timeframe's shared strategy/indicator-library reading. [valid] is false when the library had too little history. */
data class StrategyReading(val label: String, val direction: SetupDirection, val confidence: Int, val valid: Boolean = true)

/**
 * Everything known about direction on 5m, 15m and 1h, gathered once so every check reads the same picture.
 * Candle intelligence, the shared strategy library and the session AMD distribution phase are each one reading.
 */
data class TimeframeReadings(
    val m5: TimeframeReading,
    val m15: TimeframeReading,
    val h1: TimeframeReading,
    val m5Strategy: StrategyReading,
    val m15Strategy: StrategyReading,
    val h1Strategy: StrategyReading,
    /** The AMD direction, only while the session is in its distribution phase; NEUTRAL otherwise. */
    val amdDistribution: SetupDirection = SetupDirection.NEUTRAL
) {
    /** One line for the audit trail, e.g. `candles 5m SHORT/72, 15m SHORT/70, 1h LONG/55 | strategies ...`. */
    fun describe(): String =
        "candles " + listOf(m5, m15, h1).joinToString(", ") { "${it.label} ${if (it.known) it.direction.name else "NO-DATA"}/${it.score}" } +
            " | strategies " + listOf(m5Strategy, m15Strategy, h1Strategy).joinToString(", ") { "${it.label} ${if (it.valid) it.direction.name else "NO-DATA"}/${it.confidence}" } +
            " | AMD distribution ${amdDistribution.name}"

    companion object {
        /** Used when the higher/lower timeframe data could not be fetched. Every reading is unknown, so no entry can be confirmed. */
        fun unavailable(): TimeframeReadings = TimeframeReadings(
            TimeframeReading("5m", SetupDirection.NEUTRAL, 0, false),
            TimeframeReading("15m", SetupDirection.NEUTRAL, 0, false),
            TimeframeReading("1h", SetupDirection.NEUTRAL, 0, false),
            StrategyReading("5m", SetupDirection.NEUTRAL, 0, false),
            StrategyReading("15m", SetupDirection.NEUTRAL, 0, false),
            StrategyReading("1h", SetupDirection.NEUTRAL, 0, false)
        )
    }
}

/** A strategy that has an entry signal now, and the side that signal points to. */
data class LiveCandidate(val scored: Scored, val signal: Int) {
    val side: String get() = if (signal > 0) "LONG" else "SHORT"
}

/**
 * The outcome of checking one proposed side against every timeframe.
 *
 * - [blocking]: integrity failures (opposing direction, no data, a zero intelligence score). No entry policy relaxes them.
 * - [shortfalls]: quality floors that were missed (score or confidence below its minimum). The OPEN entry policy may pass them.
 * - [countertrend]: opposing readings that were accepted only because a complete reversal was confirmed.
 */
data class DirectionalVerdict(
    val side: String,
    val blocking: List<String>,
    val shortfalls: List<String>,
    val countertrend: List<String>,
    val picture: String
) {
    val allowed: Boolean get() = blocking.isEmpty()
}

/**
 * One rule for direction across the agent cycle. Pure Kotlin, so it is unit-tested without Android.
 *
 * 1. The side that is traded must be the side every timeframe and strategy consensus approves.
 * 2. A timeframe that disagrees is resolved explicitly, never silently converted into the opposite side.
 * 3. A counter-trend entry needs a complete reversal; the entry policy cannot supply that evidence.
 * 4. When the market trends, candidates that continue the trend are tried before candidates that fade it.
 */
object DirectionalGovernance {
    fun reconcile(side: String, r: TimeframeReadings, reversalConfirmed: Boolean, minScore: Int, minConfidence: Int): DirectionalVerdict {
        val want = when (side.uppercase()) {
            "LONG" -> SetupDirection.LONG
            "SHORT" -> SetupDirection.SHORT
            else -> return DirectionalVerdict(side, listOf("proposed side '$side' is not LONG or SHORT"), emptyList(), emptyList(), r.describe())
        }
        fun opposes(d: SetupDirection) = d != SetupDirection.NEUTRAL && d != want
        val blocking = ArrayList<String>()
        val shortfalls = ArrayList<String>()
        val conflicts = ArrayList<String>()

        // Missing data can neither confirm nor rule out a direction, so it fails closed in every policy and for reversals too.
        for (t in listOf(r.m5, r.m15, r.h1)) if (!t.known) blocking += "${t.label} candle history is insufficient to confirm direction"
        for (t in listOf(r.m5, r.m15)) if (t.known && t.score <= 0) blocking += "${t.label} intelligence score is ${t.score}/100: no dominant setup, wait"
        for (s in listOf(r.m5Strategy, r.m15Strategy)) if (!s.valid) blocking += "${s.label} indicator history is insufficient to confirm direction"

        // Direction. These are conflicts: blocking unless a complete reversal was confirmed.
        for (t in listOf(r.m5, r.m15)) if (t.known && t.direction != want) conflicts += "${t.label} candle intelligence is ${t.direction}, not $side"
        if (r.h1.known && opposes(r.h1.direction)) conflicts += "1h structure is ${r.h1.direction}, opposing $side"
        for (s in listOf(r.m5Strategy, r.m15Strategy)) if (s.valid && s.direction != want) conflicts += "${s.label} strategy consensus is ${s.direction}, not $side"
        if (r.h1Strategy.valid && opposes(r.h1Strategy.direction)) conflicts += "1h strategy consensus is ${r.h1Strategy.direction}, opposing $side"
        if (opposes(r.amdDistribution)) conflicts += "session AMD distribution is ${r.amdDistribution}, opposing $side"

        // Quality floors, only meaningful once the direction agrees.
        for (t in listOf(r.m5, r.m15)) if (t.known && t.score in 1 until minScore) shortfalls += "${t.label} intelligence score ${t.score} is below the ${minScore} floor"
        for (s in listOf(r.m5Strategy, r.m15Strategy)) if (s.valid && s.direction == want && s.confidence < minConfidence) shortfalls += "${s.label} strategy confidence ${s.confidence} is below the ${minConfidence} floor"

        return if (reversalConfirmed) DirectionalVerdict(side, blocking, shortfalls, conflicts, r.describe())
        else DirectionalVerdict(side, blocking + conflicts, shortfalls, emptyList(), r.describe())
    }

    /**
     * Higher is tried first. A candidate that agrees with the shared consensus leads, one that opposes it trails, and in a
     * trending market continuation outranks fading the trend, so a downtrend is not defaulted to LONG mean-reversion.
     */
    fun priority(side: String, family: String, consensus: SetupDirection?, regime: Regime): Int {
        val s = side.uppercase()
        var p = 0
        if (consensus != null && consensus != SetupDirection.NEUTRAL) p += if (consensus.name == s) 100 else -100
        val trendSide = when (regime) {
            Regime.TRENDING_UP -> "LONG"
            Regime.TRENDING_DOWN -> "SHORT"
            else -> null
        }
        if (trendSide != null) {
            if (s == trendSide) {
                p += 50
                if (family == "trend" || family == "momentum") p += 10
            } else {
                p -= 50
            }
            if (family == "meanrev") p -= 10
        }
        return p
    }

    /** Stable: candidates with equal priority keep the order of their score. */
    fun <T> rank(items: List<T>, side: (T) -> String, family: (T) -> String, score: (T) -> Double, consensus: SetupDirection?, regime: Regime): List<T> =
        items.sortedWith(
            compareByDescending<T> { priority(side(it), family(it), consensus, regime) }.thenByDescending { score(it) }
        )

    /** Last check before an order exists: the order's side must be the approved side, and must not oppose the consensus. */
    fun consistencyRefusal(side: String, intentSide: String?, consensus: SetupDirection?, reversalConfirmed: Boolean): String? {
        if (intentSide == null || !intentSide.equals(side, ignoreCase = true)) {
            return "the order side ${intentSide ?: "none"} differs from the approved side $side"
        }
        if (consensus != null && consensus != SetupDirection.NEUTRAL && !consensus.name.equals(side, ignoreCase = true) && !reversalConfirmed) {
            return "the approved side $side opposes the shared consensus $consensus and no complete reversal evidence exists"
        }
        return null
    }
}
