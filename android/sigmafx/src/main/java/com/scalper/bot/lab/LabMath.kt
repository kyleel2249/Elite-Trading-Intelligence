package com.scalper.bot.lab

import com.scalper.bot.trading.Expectation
import java.util.Locale
import java.util.Random
import kotlin.math.max
import kotlin.math.sqrt

/** Round-trip cost of one trade in percent: fee, slippage and half the spread, on both sides. */
const val LAB_ROUND_TRIP_COST_PCT = 0.18

/** One simulated trade. [entryMs] is when it was opened (for department trades, the earliest it can have been). */
data class LabTrade(
    val entryMs: Long,
    val exitMs: Long,
    val side: Int,
    val netPct: Double,
    val reason: String,
    val regime: String = "",
    val session: String = ""
)

/** The numbers that decide whether a strategy earns, from per-trade net results in percent (after costs). */
data class LabMetrics(
    val trades: Int,
    val wins: Int,
    val netPct: Double,
    val avgWinPct: Double,
    val avgLossPct: Double,
    val profitFactor: Double?,
    val maxDrawdownPct: Double,
    val sharpe: Double,
    val sortino: Double,
    val tStat: Double,
    val maxLossStreak: Int
) {
    val winRatePct: Double get() = if (trades == 0) 0.0 else wins * 100.0 / trades
    val expectancyPct: Double get() = if (trades == 0) 0.0 else netPct / trades
    val recoveryFactor: Double? get() = if (maxDrawdownPct > 0.0) netPct / maxDrawdownPct else null
    val payoff: Double? get() = if (avgLossPct < 0.0) avgWinPct / -avgLossPct else null

    fun describe(): String = if (trades == 0) "no trades" else String.format(
        Locale.US, "%d tr | WR %.0f%% | PF %s | exp %+.3f%% | net %+.2f%% | DD %.2f%% | t %.2f",
        trades, winRatePct, profitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "-", expectancyPct, netPct, maxDrawdownPct, tStat
    )

    companion object {
        fun of(pcts: List<Double>): LabMetrics {
            val n = pcts.size
            if (n == 0) return LabMetrics(0, 0, 0.0, 0.0, 0.0, null, 0.0, 0.0, 0.0, 0.0, 0)
            var net = 0.0
            var peak = 0.0
            var dd = 0.0
            var grossWin = 0.0
            var grossLoss = 0.0
            var wins = 0
            var streak = 0
            var worstStreak = 0
            var downside = 0.0
            for (v in pcts) {
                net += v
                if (v > 0.0) { wins++; grossWin += v; streak = 0 } else { grossLoss -= v; streak++; worstStreak = max(worstStreak, streak) }
                if (v < 0.0) downside += v * v
                peak = max(peak, net)
                dd = max(dd, peak - net)
            }
            val mean = net / n
            var squares = 0.0
            for (v in pcts) squares += (v - mean) * (v - mean)
            val sd = if (n > 1) sqrt(squares / (n - 1)) else 0.0
            val downDev = sqrt(downside / n)
            val losses = n - wins
            return LabMetrics(
                trades = n, wins = wins, netPct = net,
                avgWinPct = if (wins > 0) grossWin / wins else 0.0,
                avgLossPct = if (losses > 0) -grossLoss / losses else 0.0,
                profitFactor = if (grossLoss > 0.0) grossWin / grossLoss else null,
                maxDrawdownPct = dd,
                sharpe = if (sd > 0.0) mean / sd else 0.0,
                sortino = if (downDev > 0.0) mean / downDev else 0.0,
                tStat = if (sd > 0.0) mean / (sd / sqrt(n.toDouble())) else 0.0,
                maxLossStreak = worstStreak
            )
        }
    }
}

/** Bootstrap of the trade list: how often the same trades, in a different order or mix, would still have earned. */
data class MonteCarlo(
    val runs: Int,
    val probProfit: Double,
    val medianNetPct: Double,
    val p5NetPct: Double,
    val p95DrawdownPct: Double,
    val ruinProb: Double
)

object LabMonteCarlo {
    const val RUNS = 1000
    const val MIN_TRADES = 10
    /** A run that loses this much of the running total counts as ruin. */
    const val RUIN_DRAWDOWN_PCT = 25.0

    /** Seeded, so the same trades always give the same answer. Null when there are too few trades to resample. */
    fun run(pcts: List<Double>, runs: Int = RUNS, seed: Long = 42L): MonteCarlo? {
        val n = pcts.size
        if (n < MIN_TRADES) return null
        val rnd = Random(seed)
        val nets = DoubleArray(runs)
        val drawdowns = DoubleArray(runs)
        for (r in 0 until runs) {
            var net = 0.0
            var peak = 0.0
            var dd = 0.0
            for (k in 0 until n) {
                net += pcts[rnd.nextInt(n)]
                if (net > peak) peak = net
                if (peak - net > dd) dd = peak - net
            }
            nets[r] = net
            drawdowns[r] = dd
        }
        nets.sort()
        drawdowns.sort()
        fun at(a: DoubleArray, q: Double) = a[((a.size - 1) * q).toInt()]
        return MonteCarlo(
            runs, nets.count { it > 0.0 }.toDouble() / runs, at(nets, 0.5), at(nets, 0.05), at(drawdowns, 0.95),
            drawdowns.count { it >= RUIN_DRAWDOWN_PCT }.toDouble() / runs
        )
    }
}

/** One stretch of the history, tested on its own (walk-forward). */
data class LabFold(val index: Int, val fromMs: Long, val toMs: Long, val metrics: LabMetrics) {
    val judged: Boolean get() = metrics.trades >= 2
    val profitable: Boolean get() = judged && metrics.netPct > 0.0 && (metrics.profitFactor ?: Double.MAX_VALUE) >= 1.0
}

object LabFolds {
    const val COUNT = 5

    /** Splits [firstMs]..[lastMs] into [k] equal stretches of time and tests each one on its own. */
    fun split(trades: List<LabTrade>, firstMs: Long, lastMs: Long, k: Int = COUNT): List<LabFold> {
        if (lastMs <= firstMs || k < 1) return emptyList()
        val width = (lastMs - firstMs).toDouble() / k
        return (0 until k).map { i ->
            val from = firstMs + (width * i).toLong()
            val last = i == k - 1
            val until = if (last) Long.MAX_VALUE else firstMs + (width * (i + 1)).toLong()
            val inside = trades.filter { it.entryMs >= from && it.entryMs < until }.map { it.netPct }
            LabFold(i + 1, from, if (last) lastMs else until, LabMetrics.of(inside))
        }
    }

    /** Share of the folds that had enough trades to judge and made money. */
    fun profitableShare(folds: List<LabFold>): Double {
        val judged = folds.filter { it.judged }
        return if (judged.isEmpty()) 0.0 else judged.count { it.profitable }.toDouble() / judged.size
    }
}

/**
 * Decides what a strategy has earned. Every gate is about repeatable profit after costs, not about one good run:
 * enough trades, positive expectancy and profit factor, an edge that is not luck, profit on data it was not chosen on,
 * profit in most stretches of time, a bootstrap that mostly stays positive.
 */
object LabJudge {
    const val MIN_TRADES = 30
    const val MIN_OOS_TRADES = 8
    const val MIN_PROFIT_FACTOR = 1.25
    const val MIN_OOS_PROFIT_FACTOR = 1.1
    const val MIN_T_STAT = 1.0
    const val MIN_FOLD_SHARE = 0.6
    const val MIN_MC_PROFIT = 0.9

    private fun f(v: Double, dp: Int = 2) = String.format(Locale.US, "%.${dp}f", v)

    fun judge(all: LabMetrics, oos: LabMetrics, folds: List<LabFold>, mc: MonteCarlo?): LabAssessment {
        if (all.trades < MIN_TRADES) {
            return LabAssessment(LabVerdict.INSUFFICIENT, emptyList(), listOf(
                "insufficient total sample: ${all.trades}/$MIN_TRADES closed trades; this is not evidence of strategy failure"
            ))
        }
        if (oos.trades < MIN_OOS_TRADES) {
            return LabAssessment(LabVerdict.INSUFFICIENT, emptyList(), listOf(
                "insufficient out-of-sample sample: ${oos.trades}/$MIN_OOS_TRADES trades; continue controlled forward testing, not Live promotion"
            ))
        }
        val passed = ArrayList<String>()
        val unmet = ArrayList<String>()
        fun check(ok: Boolean, good: String, bad: String) { if (ok) passed += good else unmet += bad }
        val pf = all.profitFactor
        check(all.netPct > 0.0, "profitable after costs (net ${f(all.netPct)}%)", "not profitable after costs (net ${f(all.netPct)}%)")
        check(pf == null || pf >= MIN_PROFIT_FACTOR, "profit factor ${pf?.let { f(it) } ?: "n/a"}", "profit factor ${pf?.let { f(it) }} is below $MIN_PROFIT_FACTOR")
        check(all.tStat >= MIN_T_STAT, "edge is distinguishable from luck (t ${f(all.tStat)})", "edge is not distinguishable from luck (t ${f(all.tStat)}, $MIN_T_STAT needed)")
        check(oos.trades >= MIN_OOS_TRADES, "${oos.trades} out-of-sample trades", "only ${oos.trades} out-of-sample trades, $MIN_OOS_TRADES needed")
        val oosPf = oos.profitFactor
        check(oos.trades > 0 && oos.netPct > 0.0 && (oosPf == null || oosPf >= MIN_OOS_PROFIT_FACTOR),
            "profitable on data it was not chosen on (${oos.describe()})", "fails on data it was not chosen on (${oos.describe()})")
        val share = LabFolds.profitableShare(folds)
        check(share >= MIN_FOLD_SHARE, "${(share * 100).toInt()}% of walk-forward stretches profitable", "only ${(share * 100).toInt()}% of walk-forward stretches profitable, ${(MIN_FOLD_SHARE * 100).toInt()}% needed")
        if (mc != null) check(mc.probProfit >= MIN_MC_PROFIT, "${(mc.probProfit * 100).toInt()}% of resampled runs profitable", "only ${(mc.probProfit * 100).toInt()}% of resampled runs profitable")
        // With enough trades overall but too few out of sample, and nothing else wrong, the strategy has not failed: it is
        // still unproven on unseen data.
        val oosShort = oos.trades < MIN_OOS_TRADES
        val onlyUnseenEvidence = oosShort && unmet.all { it.startsWith("only ${oos.trades} out-of-sample") || it.startsWith("fails on data it was not chosen on") }
        val verdict = when {
            unmet.isEmpty() -> LabVerdict.PROFITABLE
            onlyUnseenEvidence -> LabVerdict.INSUFFICIENT
            all.netPct > 0.0 && oos.trades > 0 && oos.netPct > 0.0 && (pf == null || pf >= 1.1) -> LabVerdict.PROMISING
            else -> LabVerdict.REJECTED
        }
        return LabAssessment(verdict, passed, unmet)
    }
}

object LabAnalyzer {
    /** Share of the history used to choose a strategy; the rest is out-of-sample. */
    const val OUT_OF_SAMPLE_FROM = 0.6

    fun analyze(target: LabTarget, trades: List<LabTrade>, bars: Int, firstMs: Long, lastMs: Long, atMs: Long = System.currentTimeMillis()): LabResult {
        val sorted = trades.sortedBy { it.entryMs }
        val pcts = sorted.map { it.netPct }
        val metrics = LabMetrics.of(pcts)
        val cut = firstMs + ((lastMs - firstMs) * OUT_OF_SAMPLE_FROM).toLong()
        val oosTrades = sorted.filter { it.entryMs >= cut }
        val oosPcts = oosTrades.map { it.netPct }
        val oos = LabMetrics.of(oosPcts)
        val folds = LabFolds.split(sorted, firstMs, lastMs)
        val mc = LabMonteCarlo.run(pcts)
        val byRegime = sorted.filter { it.regime.isNotEmpty() }.groupBy { it.regime }.mapValues { e -> LabMetrics.of(e.value.map { it.netPct }) }
        val bySession = sorted.filter { it.session.isNotEmpty() }.groupBy { it.session }.mapValues { e -> LabMetrics.of(e.value.map { it.netPct }) }
        val assessment = LabJudge.judge(metrics, oos, folds, mc)
        val expectation = if (oosPcts.isEmpty()) null else {
            val n = oosPcts.size
            val mean = oosPcts.average()
            var squares = 0.0
            for (v in oosPcts) squares += (v - mean) * (v - mean)
            Expectation(n, mean, oosPcts.count { it > 0.0 } * 100.0 / n, if (n > 1) sqrt(squares / (n - 1)) else 0.0)
        }
        return LabResult(target, bars, firstMs, lastMs, sorted, metrics, oos, folds, mc, byRegime, bySession, assessment, expectation, atMs)
    }
}
