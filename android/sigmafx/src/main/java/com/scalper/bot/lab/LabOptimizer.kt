package com.scalper.bot.lab

import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.ProfitFirstScalpingPolicy
import java.util.Locale
import kotlin.math.sqrt

/** One setting of the sweep: the stop in ATRs and the reward:risk, with how it did on each half of the history. */
data class ParamCell(
    val slAtr: Double,
    val rewardRisk: Double,
    val isTrades: Int,
    val isNetPct: Double,
    val isProfitFactor: Double?,
    val oosTrades: Int,
    val oosNetPct: Double,
    val oosProfitFactor: Double?
) {
    /** Profitable on the part it was chosen on and on the part it was not, each with enough trades to mean something. */
    val holds: Boolean get() = isTrades >= LabOptimizer.MIN_IN_SAMPLE_TRADES && isNetPct > 0.0 && oosTrades >= LabOptimizer.MIN_OOS_TRADES && oosNetPct > 0.0
}

/**
 * Parameter robustness. A strategy that only works with one exact stop and target is curve-fitted; one that earns across
 * the neighbouring settings has a real edge. The best setting is chosen on the first 60% of the history and then checked
 * on the last 40%, which it never saw.
 */
data class OptimizationReport(val cells: List<ParamCell>, val best: ParamCell, val holdShare: Double, val robust: Boolean) {
    fun lines(): List<String> {
        fun f(v: Double, dp: Int = 2) = String.format(Locale.US, "%.${dp}f", v)
        val holding = cells.count { it.holds }
        return listOf(
            "Parameter sweep: stop ${f(cells.minOf { it.slAtr }, 1)} to ${f(cells.maxOf { it.slAtr }, 1)} ATR x reward:risk ${f(cells.minOf { it.rewardRisk }, 1)} to ${f(cells.maxOf { it.rewardRisk }, 1)} " +
                "(${cells.size} settings), chosen on the first 60% of the history and checked on the last 40%.",
            "Best on the first 60%: stop ${f(best.slAtr, 1)} ATR, reward:risk ${f(best.rewardRisk, 1)}: net ${String.format(Locale.US, "%+.2f", best.isNetPct)}% over ${best.isTrades} trades; " +
                "on the last 40% net ${String.format(Locale.US, "%+.2f", best.oosNetPct)}% over ${best.oosTrades} trades.",
            "$holding of ${cells.size} nearby settings profit on both halves (${(holdShare * 100).toInt()}%): the edge is ${if (robust) "ROBUST to its settings" else "FRAGILE, it depends on exact settings"}."
        )
    }
}

object LabOptimizer {
    val SL_ATR = listOf(1.0, 1.5, 2.0, 2.5)
    val REWARD_RISK = listOf(1.5, 2.0, 3.0)
    const val MIN_IN_SAMPLE_TRADES = 10
    const val MIN_OOS_TRADES = 5
    /** Share of the settings that must profit on both halves for the edge to count as robust. */
    const val ROBUST_SHARE = 0.5
    private const val MAX_BARS = 48
    private const val FIRST_BAR = 80

    private fun plan(s: Series, atr: DoubleArray, votes: IntArray, i: Int, slAtr: Double, rr: Double): SignalPlan? {
        val d = votes[i]
        if (d == 0 || (i > 0 && votes[i - 1] == d)) return null
        val a = atr.getOrElse(i) { Double.NaN }
        val widest = maxOf(0.25, ProfitFirstScalpingPolicy.MAX_STRUCTURAL_STOP_PERCENT)
        val sl = if (a.isFinite() && a > 0.0 && s.c[i] > 0.0) minOf(maxOf(slAtr * a / s.c[i] * 100.0, 0.25), widest) else 0.5
        return SignalPlan(d, sl * rr, sl, MAX_BARS)
    }

    /** The trades one library strategy makes with a given stop (in ATRs) and reward:risk. */
    fun tradesFor(s: Series, votes: IntArray, atr: DoubleArray, slAtr: Double, rr: Double, check: () -> Unit = {}): List<LabTrade> =
        LabEngine.simulate(s, FIRST_BAR, atr, { "" to "" }, check) { i -> plan(s, atr, votes, i, slAtr, rr) }

    /** Runs the whole sweep. Null when the history is too short or no setting has enough trades to choose from. */
    fun optimize(s: Series, votes: IntArray, atr: DoubleArray, check: () -> Unit = {}): OptimizationReport? {
        if (s.size < 200) return null
        val cut = s.t[(s.size * LabAnalyzer.OUT_OF_SAMPLE_FROM).toInt().coerceIn(1, s.size - 1)]
        val cells = ArrayList<ParamCell>()
        for (sl in SL_ATR) {
            for (rr in REWARD_RISK) {
                check()
                val trades = tradesFor(s, votes, atr, sl, rr, check)
                val inside = LabMetrics.of(trades.filter { it.entryMs < cut }.map { it.netPct })
                val outside = LabMetrics.of(trades.filter { it.entryMs >= cut }.map { it.netPct })
                cells += ParamCell(sl, rr, inside.trades, inside.netPct, inside.profitFactor, outside.trades, outside.netPct, outside.profitFactor)
            }
        }
        return summarize(cells)
    }

    fun summarize(cells: List<ParamCell>): OptimizationReport? {
        val eligible = cells.filter { it.isTrades >= MIN_IN_SAMPLE_TRADES }
        if (eligible.isEmpty()) return null
        val best = eligible.maxByOrNull { it.isNetPct / sqrt(it.isTrades.toDouble()) } ?: return null
        val share = cells.count { it.holds }.toDouble() / cells.size
        val robust = share >= ROBUST_SHARE && best.oosTrades >= MIN_OOS_TRADES && best.oosNetPct > 0.0
        return OptimizationReport(cells, best, share, robust)
    }

    /** Attaches the sweep. A strategy that earns only with exact settings cannot stay PROFITABLE: it is held at PROMISING. */
    fun withOptimization(r: LabResult, o: OptimizationReport?): LabResult {
        if (o == null) return r
        val pct = (o.holdShare * 100).toInt()
        val a = r.assessment
        val assessment = when {
            o.robust -> LabAssessment(a.verdict, a.passed + "profit holds across nearby settings ($pct% of them)", a.unmet)
            a.verdict == LabVerdict.PROFITABLE ->
                LabAssessment(LabVerdict.PROMISING, a.passed, a.unmet + "fragile settings: only $pct% of nearby stop and target settings profit on both halves of the history")
            else -> LabAssessment(a.verdict, a.passed, a.unmet + "fragile settings: only $pct% of nearby stop and target settings profit on both halves of the history")
        }
        return r.copy(optimization = o, assessment = assessment)
    }
}

object LabBenchmark {
    /** What simply holding would have done over the candles tested, in percent. */
    fun holdPct(s: Series): Double = if (s.size > 1 && s.c[0] > 0.0) (s.c[s.size - 1] / s.c[0] - 1.0) * 100.0 else 0.0
}
