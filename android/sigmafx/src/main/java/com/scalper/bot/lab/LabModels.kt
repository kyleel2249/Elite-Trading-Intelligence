package com.scalper.bot.lab

import com.scalper.bot.trading.Expectation

/** What kind of strategy a lab result belongs to. */
enum class LabKind(val label: String) {
    LIBRARY("Indicator and agent library"),
    DEPARTMENT("Department"),
    RETEST("FX retest agent"),
    BOOK("Learned strategy")
}

/** One strategy on one market and timeframe. [key] is stable, so a forward test can find its strategy again. */
data class LabTarget(val kind: LabKind, val id: String, val label: String, val symbol: String, val interval: String) {
    val key: String get() = "${kind.name}|$id|$symbol|$interval"
}

/** Order matters: it is the order verdicts are listed in. */
enum class LabVerdict(val label: String) {
    PROFITABLE("PROFITABLE"),
    PROMISING("PROMISING"),
    INSUFFICIENT("NOT ENOUGH TRADES"),
    REJECTED("REJECTED")
}

data class LabAssessment(val verdict: LabVerdict, val passed: List<String>, val unmet: List<String>)

/** Everything one backtest of one strategy produced. */
data class LabResult(
    val target: LabTarget,
    val bars: Int,
    val firstMs: Long,
    val lastMs: Long,
    val trades: List<LabTrade>,
    val metrics: LabMetrics,
    /** The last 40% of the history: trades the strategy was not chosen on. */
    val outOfSample: LabMetrics,
    val folds: List<LabFold>,
    val monteCarlo: MonteCarlo?,
    val byRegime: Map<String, LabMetrics>,
    val bySession: Map<String, LabMetrics>,
    val assessment: LabAssessment,
    /** What the out-of-sample trades promise, for the forward test to be compared with. */
    val expectation: Expectation?,
    val atMs: Long,
    /** How robust the strategy is to its own stop and target settings (library strategies). */
    val optimization: OptimizationReport? = null,
    /** Buy and hold over the same candles, in percent, for comparison. */
    val benchmarkPct: Double? = null
)

/** The market as the lab sees it now, and which strategies have earned in that kind of market. */
data class MarketView(
    val symbol: String,
    val regime: String,
    val atrPct: Double,
    val moveDayPct: Double,
    val bestNow: List<String>,
    /** Buy and hold over the candles tested. */
    val holdPct: Double = 0.0
)

/** How much history a run uses. */
enum class LabDepth(val label: String, val bars: Int, val intervals: List<String>) {
    QUICK("Quick: H1 + M5, 500 M5 candles", 500, listOf("5m")),
    FULL("Full: H1 + M5, 1000 M5 candles", 1000, listOf("5m")),
    DEEP("Deep: H1 + M5, 5000 M5 candles (slower)", 5000, listOf("5m"))
}
