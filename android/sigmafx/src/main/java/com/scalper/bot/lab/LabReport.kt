package com.scalper.bot.lab

import com.scalper.bot.trading.ForwardCheck
import com.scalper.bot.trading.ForwardComparison
import com.scalper.bot.trading.ForwardState
import java.time.Instant
import java.util.Locale

/** One forward test: the strategy, when it started, what testing promised and the trades it has made since. */
data class ForwardEntry(
    val target: LabTarget,
    val startMs: Long,
    val expectation: com.scalper.bot.trading.Expectation?,
    val trades: List<LabTrade>,
    /** True when the baseline comes from a thin historical sample; it can guide only, never establish Live readiness. */
    val expectationProvisional: Boolean = false
)

data class ForwardView(val entry: ForwardEntry, val comparison: ForwardComparison) {
    /** Backtest and forward test agree: enough forward trades, and they are keeping up with what testing promised. */
    val established: Boolean get() = !entry.expectationProvisional && comparison.state == ForwardState.ON_TRACK && comparison.trades >= ForwardCheck.MIN_TRADES
}

/** Text for the screen and for the session PDF. Pure Kotlin. */
object LabReport {
    private fun f(v: Double, dp: Int = 2) = String.format(Locale.US, "%.${dp}f", v)
    fun time(ms: Long): String = Instant.ofEpochMilli(ms).toString().replace('T', ' ').take(16) + " UTC"

    fun headline(r: LabResult): String = r.metrics.describe()

    fun detail(r: LabResult): List<String> {
        val m = r.metrics
        val lines = ArrayList<String>()
        when (r.assessment.verdict) {
            LabVerdict.INSUFFICIENT -> {
                lines += "DISPOSITION: INSUFFICIENT EVIDENCE — NOT A STRATEGY FAILURE."
                lines += "This strategy must remain eligible for controlled forward testing. It is not eligible for Live promotion from this result."
            }
            LabVerdict.REJECTED -> {
                lines += "DISPOSITION: GENUINE STRATEGY FAILURE — the minimum total and out-of-sample samples were met, but one or more performance/risk tests failed."
            }
            LabVerdict.PROMISING -> lines += "DISPOSITION: PROMISING — preliminary edge detected; continue independent forward/holdout validation. Not Live-approved."
            LabVerdict.PROFITABLE -> lines += "DISPOSITION: HISTORICALLY PROFITABLE — independent Critic, holdout, forward and Live execution approvals are still required."
        }
        lines += "Sample gate: ${r.metrics.trades}/${LabJudge.MIN_TRADES} total trades; ${r.outOfSample.trades}/${LabJudge.MIN_OOS_TRADES} out-of-sample trades."
        lines += "History: ${r.bars} candles, ${time(r.firstMs)} to ${time(r.lastMs)}. Costs: 0.06% fee per side, 0.03% slippage and half-spread per fill."
        lines += "All trades: ${m.describe()}"
        lines += "Avg win ${String.format(Locale.US, "%+.3f", m.avgWinPct)}%, avg loss ${String.format(Locale.US, "%+.3f", m.avgLossPct)}%, payoff ${m.payoff?.let { f(it) } ?: "-"}, " +
            "Sharpe per trade ${f(m.sharpe)}, Sortino ${f(m.sortino)}, recovery ${m.recoveryFactor?.let { f(it) } ?: "-"}, worst loss streak ${m.maxLossStreak}"
        r.benchmarkPct?.let {
            lines += "Buy and hold over the same candles: ${String.format(Locale.US, "%+.2f", it)}% (the strategy is in the market only part of the time; its net is the sum of its trade results)."
        }
        lines += "Out-of-sample (last 40% of the history, not used to choose it): ${r.outOfSample.describe()}"
        r.folds.forEach { lines += "Walk-forward stretch ${it.index}: ${it.metrics.describe()}" }
        r.monteCarlo?.let {
            lines += "Monte Carlo (${it.runs} resamples): ${(it.probProfit * 100).toInt()}% profitable, median net ${String.format(Locale.US, "%+.2f", it.medianNetPct)}%, " +
                "worst 5% net ${String.format(Locale.US, "%+.2f", it.p5NetPct)}%, 95th percentile drawdown ${f(it.p95DrawdownPct)}%, ruin risk ${(it.ruinProb * 100).toInt()}%"
        }
        r.optimization?.let { lines += it.lines() }
        r.byRegime.toSortedMap().forEach { (k, v) -> lines += "Market ${k.lowercase(Locale.US).replace('_', ' ')}: ${v.describe()}" }
        r.bySession.toSortedMap().forEach { (k, v) -> lines += "Session $k: ${v.describe()}" }
        r.assessment.passed.forEach { lines += "Passed: $it" }
        r.assessment.unmet.forEach { lines += "Unmet condition: $it" }
        return lines
    }

    /** Why one idea was set aside: every filter it did not clear, the numbers behind it and what happens next. */
    fun discarded(r: LabResult): List<String> {
        val thin = r.assessment.verdict == LabVerdict.INSUFFICIENT
        val lines = arrayListOf("${r.assessment.verdict.label}: ${r.target.label} ${r.target.symbol} ${r.target.interval}")
        lines += "  Evidence: ${headline(r)}; out of sample: ${r.outOfSample.describe()}"
        if (r.assessment.unmet.isEmpty()) lines += "  No filter detail was saved for this result."
        r.assessment.unmet.forEach { lines += "  Filter not cleared: $it" }
        if (r.assessment.passed.isNotEmpty()) lines += "  Cleared: ${r.assessment.passed.joinToString("; ")}"
        lines += if (thin) "  Next: not rejected. If it has not lost money so far it is followed in a forward test with no orders, and judged again on the next backtest."
            else "  Next: not forward tested automatically. It is judged again on the next backtest; a changed result changes this verdict."
        return lines
    }

    /** Every trade of one result as CSV, to analyse elsewhere. */
    fun tradesCsv(r: LabResult): String {
        val sb = StringBuilder("entry_utc,exit_utc,side,net_pct,exit_reason,market,session\n")
        for (t in r.trades) {
            sb.append(time(t.entryMs)).append(',').append(time(t.exitMs)).append(',')
                .append(if (t.side > 0) "LONG" else if (t.side < 0) "SHORT" else "-").append(',')
                .append(String.format(Locale.US, "%.4f", t.netPct)).append(',').append(t.reason).append(',')
                .append(t.regime).append(',').append(t.session.replace(',', ' ')).append('\n')
        }
        return sb.toString()
    }

    fun marketLine(v: MarketView): String =
        currentMarketLine(v)

    private fun currentMarketLine(v: MarketView): String =
        "${v.symbol}: market ${v.regime.lowercase(Locale.US).replace('_', ' ')}, volatility (ATR) ${f(v.atrPct)}%, 24h move ${String.format(Locale.US, "%+.2f", v.moveDayPct)}%, " +
            "buy and hold over the tested candles ${String.format(Locale.US, "%+.2f", v.holdPct)}%" +
            if (v.bestNow.isEmpty()) "; no strategy has proven itself in this kind of market yet" else "; earning in this market: ${v.bestNow.joinToString(", ")}"

    fun forwardLine(v: ForwardView): String =
        (if (v.established) "ESTABLISHED " else if (v.entry.expectationProvisional) "PROVISIONAL " else "") +
            "${v.entry.target.label} ${v.entry.target.symbol} ${v.entry.target.interval}, started ${time(v.entry.startMs)}: ${v.comparison.state.name.lowercase(Locale.US).replace('_', ' ')} - ${v.comparison.message}" +
            if (v.entry.expectationProvisional) " Thin historical baseline; this forward test cannot establish Live approval." else ""

    /** The whole lab as text lines, for the end-of-session PDF. */
    fun full(results: List<LabResult>, markets: List<MarketView>, forward: List<ForwardView>): List<String> {
        val lines = ArrayList<String>()
        if (results.isEmpty()) {
            lines += "No backtest has been run or saved. Open Backtesting and forward testing on the Trade screen and run one."
        } else {
            lines += "Backtest finished ${time(results.maxOf { it.atMs })}: ${results.size} strategy tests."
            LabVerdict.values().forEach { v ->
                lines += "${v.label}: ${results.count { it.assessment.verdict == v }}"
            }
            lines += ""
            lines += "MARKET EVALUATION"
            markets.forEach { lines += marketLine(it) }
            lines += ""
            lines += "ESTABLISHED PROFITABLE STRATEGIES AND PROMISING CANDIDATES"
            results.filter { it.assessment.verdict == LabVerdict.PROFITABLE || it.assessment.verdict == LabVerdict.PROMISING }.forEach { r ->
                lines += ""
                lines += "${r.assessment.verdict.label}: ${r.target.label} ${r.target.symbol} ${r.target.interval}"
                detail(r).forEach { lines += "  $it" }
            }
            lines += ""
            lines += "NOT ENOUGH EVIDENCE (not failed strategies: there are too few trades to say whether they work)"
            val thin = results.filter { it.assessment.verdict == LabVerdict.INSUFFICIENT }
            if (thin.isEmpty()) lines += "None."
            thin.forEach { lines += discarded(it) }
            lines += ""
            lines += "REJECTED STRATEGIES (enough trades to judge, and the results fell short)"
            val failed = results.filter { it.assessment.verdict == LabVerdict.REJECTED }
            if (failed.isEmpty()) lines += "None."
            failed.forEach { lines += discarded(it) }
        }
        lines += ""
        lines += "FORWARD TESTS (${forward.size}, ${forward.count { it.established }} established: backtest and forward results agree)"
        if (forward.isEmpty()) lines += "No forward test is running." else forward.forEach { lines += forwardLine(it) }
        return lines
    }
}
