package com.scalper.bot.trading

import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** 90% range for the average result of one trade. */
data class MeanInterval(val lowPct: Double, val highPct: Double)

/**
 * Resampled futures of the same trades in a different order. [medianDrawdownPct] and [badDrawdownPct] (95th percentile)
 * are peak-to-trough falls of the running total in percent; [profitableShare] is the share of resampled runs ending above
 * zero.
 */
data class DrawdownRisk(val medianDrawdownPct: Double, val badDrawdownPct: Double, val profitableShare: Double)

/**
 * How much a backtest result can be trusted: coverage, consistency over time and the uncertainty of the average.
 * Reported alongside validation; it does not change what passes. Deterministic and pure Kotlin.
 */
object BacktestEvidence {
    const val FOLDS = 5
    private const val RESAMPLES = 2_000
    private const val MIN_FOR_INTERVAL = 5
    private const val Z_ONE_SIDED_95 = 1.645
    private const val DAY_MS = 86_400_000.0

    fun meanInterval(netPcts: List<Double>, seed: Long = 17L): MeanInterval? {
        val n = netPcts.size
        if (n < MIN_FOR_INTERVAL) return null
        val random = Random(seed)
        val values = netPcts.toDoubleArray()
        val means = DoubleArray(RESAMPLES) {
            var sum = 0.0
            repeat(n) { sum += values[random.nextInt(n)] }
            sum / n
        }
        means.sort()
        return MeanInterval(means[(RESAMPLES * 0.05).toInt()], means[(RESAMPLES * 0.95).toInt() - 1])
    }

    /** Equal stretches of time: how many with trades there were, and how many of those earned. */
    fun folds(trades: List<DeptTrade>, firstMs: Long, lastMs: Long, count: Int = FOLDS): Pair<Int, Int> {
        val span = (lastMs - firstMs).coerceAtLeast(1L)
        val groups = trades.groupBy { ((it.atMs - firstMs) * count / span).toInt().coerceIn(0, count - 1) }
        return groups.values.count { fold -> fold.sumOf { it.netPct } > 0.0 } to groups.size
    }

    /** Roughly how many trades are needed before an average this size can be told apart from zero. Null when not positive. */
    fun tradesNeeded(netPcts: List<Double>): Int? {
        if (netPcts.size < 2) return null
        val mean = netPcts.average()
        if (mean <= 0.0) return null
        val sd = sqrt(netPcts.sumOf { (it - mean) * (it - mean) } / (netPcts.size - 1))
        val needed = ceil((Z_ONE_SIDED_95 * sd / mean).let { it * it })
        return needed.coerceIn(1.0, 1_000_000.0).toInt()
    }

    /** Bootstrap of the trade sequence: how deep the running total can fall with the same trades in another order. */
    fun drawdownRisk(netPcts: List<Double>, seed: Long = 29L): DrawdownRisk? {
        val n = netPcts.size
        if (n < MIN_FOR_INTERVAL) return null
        val random = Random(seed)
        val values = netPcts.toDoubleArray()
        val drawdowns = DoubleArray(RESAMPLES)
        var profitable = 0
        for (k in 0 until RESAMPLES) {
            var total = 0.0; var peak = 0.0; var worst = 0.0
            repeat(n) {
                total += values[random.nextInt(n)]
                if (total > peak) peak = total
                if (peak - total > worst) worst = peak - total
            }
            drawdowns[k] = worst
            if (total > 0.0) profitable++
        }
        drawdowns.sort()
        return DrawdownRisk(drawdowns[RESAMPLES / 2], drawdowns[(RESAMPLES * 0.95).toInt() - 1], profitable.toDouble() / RESAMPLES)
    }

    /** Per-trade Sharpe ratio (mean over standard deviation). Null without spread. */
    fun sharpe(netPcts: List<Double>): Double? {
        if (netPcts.size < 2) return null
        val mean = netPcts.average()
        val sd = sqrt(netPcts.sumOf { (it - mean) * (it - mean) } / (netPcts.size - 1))
        return if (sd > 0.0) mean / sd else null
    }

    /**
     * Probabilistic Sharpe ratio (Bailey and Lopez de Prado): the probability that the true per-trade Sharpe ratio is
     * above [benchmark], allowing for the sample size and for skewed or fat-tailed trade results.
     */
    fun probabilisticSharpe(netPcts: List<Double>, benchmark: Double = 0.0): Double? {
        val n = netPcts.size
        if (n < MIN_FOR_INTERVAL) return null
        val sr = sharpe(netPcts) ?: return null
        val mean = netPcts.average()
        val sd = sqrt(netPcts.sumOf { (it - mean) * (it - mean) } / n)
        if (sd <= 0.0) return null
        val skew = netPcts.sumOf { ((it - mean) / sd).let { z -> z * z * z } } / n
        val kurt = netPcts.sumOf { ((it - mean) / sd).let { z -> z * z * z * z } } / n
        val denom = 1.0 - skew * sr + (kurt - 1.0) / 4.0 * sr * sr
        if (denom <= 0.0) return null
        return normalCdf((sr - benchmark) * sqrt((n - 1).toDouble()) / sqrt(denom))
    }

    /**
     * The Sharpe ratio the best of [trials] unrelated strategies would show by luck alone, given how much the trials'
     * Sharpe ratios vary ([trialSharpeVariance]). Testing many pairs and keeping the best one needs to clear this bar.
     */
    fun luckBenchmark(trials: Int, trialSharpeVariance: Double): Double {
        if (trials < 2 || trialSharpeVariance <= 0.0) return 0.0
        val gamma = 0.5772156649
        val n = trials.toDouble()
        return sqrt(trialSharpeVariance) * ((1 - gamma) * normalQuantile(1 - 1 / n) + gamma * normalQuantile(1 - 1 / (n * Math.E)))
    }

    /** Standard normal cumulative distribution (Abramowitz and Stegun 7.1.26, error under 1.5e-7). */
    fun normalCdf(x: Double): Double {
        val z = abs(x) / sqrt(2.0)
        val t = 1.0 / (1.0 + 0.3275911 * z)
        val erf = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-z * z)
        return if (x >= 0) 0.5 * (1.0 + erf) else 0.5 * (1.0 - erf)
    }

    /** Inverse standard normal (Acklam's rational approximation, relative error under 1.2e-9). */
    fun normalQuantile(p: Double): Double {
        require(p > 0.0 && p < 1.0)
        val a = doubleArrayOf(-39.69683028665376, 220.9460984245205, -275.9285104469687, 138.3577518672690, -30.66479806614716, 2.506628277459239)
        val b = doubleArrayOf(-54.47609879822406, 161.5858368580409, -155.6989798598866, 66.80131188771972, -13.28068155288572)
        val c = doubleArrayOf(-0.007784894002430293, -0.3223964580411365, -2.400758277161838, -2.549732539343734, 4.374664141464968, 2.938163982698783)
        val d = doubleArrayOf(0.007784695709041462, 0.3224671290700398, 2.445134137142996, 3.754408661907416)
        val low = 0.02425
        return when {
            p < low -> { val q = sqrt(-2 * ln(p)); (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
            p > 1 - low -> { val q = sqrt(-2 * ln(1 - p)); -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
            else -> { val q = p - 0.5; val r = q * q; (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1) }
        }
    }

    fun lines(report: BacktestReport): List<String> {
        val nets = report.trades.map { it.netPct }
        val days = (report.lastMs - report.firstMs).coerceAtLeast(0L) / DAY_MS
        val out = ArrayList<String>()
        out += String.format(Locale.US, "Coverage: %d candles over %.1f days, %d trades", report.bars, days, nets.size)
        val (profitable, used) = folds(report.trades, report.firstMs, report.lastMs)
        if (used > 0) out += "Consistency: $profitable of $used time slices profitable"
        meanInterval(nets)?.let {
            val verdict = when {
                it.lowPct > 0.0 -> "above zero"
                it.highPct < 0.0 -> "below zero"
                else -> "not distinguishable from zero"
            }
            out += String.format(Locale.US, "Average per trade, 90%% range: %+.3f%% to %+.3f%% (%s)", it.lowPct, it.highPct, verdict)
        }
        tradesNeeded(nets)?.let { if (it > nets.size) out += "Sample: about $it trades needed to confirm this average, ${nets.size} so far" }
        drawdownRisk(nets)?.let {
            out += String.format(Locale.US, "Drawdown, same trades reshuffled: typical %.2f%%, bad case (1 in 20) %.2f%%; %.0f%% of reshuffles end in profit",
                it.medianDrawdownPct, it.badDrawdownPct, it.profitableShare * 100)
        }
        probabilisticSharpe(nets)?.let { out += String.format(Locale.US, "Chance the true average per trade is positive (allowing for uneven results): %.0f%%", it * 100) }
        return out
    }

    /** One line per department with every tested pair's trades together. */
    fun pooled(reports: List<BacktestReport>): List<String> = reports.groupBy { it.dept }.map { (dept, list) ->
        val nets = list.flatMap { r -> r.trades }.sortedBy { it.atMs }.map { it.netPct }
        val range = meanInterval(nets)?.let { String.format(Locale.US, " | 90%% range %+.3f%% to %+.3f%%", it.lowPct, it.highPct) } ?: ""
        "${dept.label}, ${list.size} pair(s) together: ${TradeStats.of(nets).describe()}$range${selectionNote(list)}"
    }

    /**
     * With several pairs tested, the best one looks good partly by luck. This says whether the best pair's per-trade Sharpe
     * ratio still clears the luck bar for that many tries (deflated Sharpe ratio), as a probability.
     */
    internal fun selectionNote(reports: List<BacktestReport>): String {
        val sharpes = reports.mapNotNull { r -> r.trades.map { it.netPct }.takeIf { it.size >= MIN_FOR_INTERVAL }?.let { sharpe(it) } }
        if (sharpes.size < 2) return ""
        val mean = sharpes.average()
        val variance = sharpes.sumOf { (it - mean) * (it - mean) } / (sharpes.size - 1)
        val best = reports.filter { it.trades.size >= MIN_FOR_INTERVAL }.maxByOrNull { r -> sharpe(r.trades.map { it.netPct }) ?: Double.NEGATIVE_INFINITY } ?: return ""
        val chance = probabilisticSharpe(best.trades.map { it.netPct }, luckBenchmark(sharpes.size, variance)) ?: return ""
        return String.format(Locale.US, " | best pair %s beats luck across %d tries: %.0f%%", best.symbol, sharpes.size, chance * 100)
    }
}
