package com.scalper.bot.agents

import java.util.Locale

/** A report written after EVERY closed trade: what happened, what the agents expected, and what was learned. */
data class TradeReport(
    val id: String,
    val atMs: Long,
    val symbol: String,
    val broker: String,
    val side: String,
    val strategyId: String?,
    val entryPrice: Double,
    val exitPrice: Double,
    val pnlPct: Double,
    val pnlUsd: Double,
    val exitReason: String,
    val dataMode: String,          // REAL | SIMULATED | NO_STRATEGY
    val panel: List<String>,       // what each independent analyst said at entry
    val expectedPf: Double?,       // in-sample/out-of-sample profit factor the strategy was approved with
    val notes: List<String>,
    val executionMode: String = "LIVE",
    val openedAtMs: Long = 0L,
    val entrySession: String = "UNKNOWN",
    val exitSession: String = "UNKNOWN",
    val strategyVersion: String? = null,
    /** Gross price P&L before costs; null for historical reports created before fee breakdowns were stored. */
    val grossPnlUsd: Double? = null,
    /** Total fees and execution charges deducted from gross P&L; positive means cost. */
    val feesUsd: Double? = null,
    /** Signed funding cash flow; positive is a credit, negative is a cost. */
    val fundingUsd: Double? = null,
    /** Empirical out-of-sample win rate, not a guaranteed probability. */
    val probabilityPct: Double? = null,
    val probabilitySampleTrades: Int = 0,
    val responsibleAgents: List<String> = emptyList(),
    val tactics: List<String> = emptyList(),
    val analysis: List<String> = emptyList(),
    val recommendations: List<String> = emptyList()
)

object TradeReporter {
    private fun f(d: Double, dp: Int = 2) = String.format(Locale.US, "%.${dp}f", d)

    fun build(
        id: String,
        nowMs: Long,
        symbol: String,
        broker: String,
        side: String,
        entryPrice: Double,
        exitPrice: Double,
        pnlPct: Double,
        pnlUsd: Double,
        exitReason: String,
        cycle: CycleReport?,
        strategyId: String?,
        book: StrategyBook,
        executionMode: String = "LIVE"
    ): TradeReport {
        val notes = mutableListOf<String>()
        val won = pnlUsd > 0.0
        notes += if (won) "Win: ${f(pnlPct, 3)}% ($exitReason)." else "Loss: ${f(pnlPct, 3)}% ($exitReason)."
        val expected = cycle?.chosen?.let { minOf(it.inSample.profitFactor, it.outOfSample.profitFactor) }
        if (strategyId == null) {
            notes += "No agent strategy was attached to this trade, so there is no backtest to compare against."
            if (!won) notes += "Critic: this loss is queued; the Critic develops and tests new rules for this pair."
        } else {
            expected?.let { notes += "Approved with backtest PF ${f(it)}; one trade cannot confirm or refute that." }
            val entry = book.get(strategyId)
            if (entry != null) {
                val r = com.scalper.bot.strategy.BacktestResult.of(entry.outcomes)
                notes += "Realised so far: ${r.trades} trades, PF ${f(r.profitFactor)}, net ${f(r.netPct)}%, status ${entry.status}."
            }
            if (!won) notes += "Critic: this loss is queued; the next cycle re-examines this strategy's exact losing trades and may rewrite one rule."
        }
        val used = strategyId?.let { book.get(it) }
        notes += when {
            used != null -> "Strategy used: ${RuleText.describe(used.spec)}"
            strategyId != null -> "Strategy used: $strategyId"
            else -> "Strategy used: manual order (no strategy)."
        }
        val panel = cycle?.panel?.notes?.map { "${it.agent}: ${it.stance}${if (it.veto) " (VETO)" else ""} - ${it.reasons.joinToString("; ").ifEmpty { "no objections" }}" } ?: emptyList()
        val mode = when {
            cycle != null -> cycle.dataLabel
            strategyId == null -> "NO_STRATEGY"
            else -> "REAL"
        }
        val entrySession = cycle?.session?.name ?: "UNKNOWN"
        val exitSession = SessionRuntime.current()?.name ?: "OUTSIDE_SESSION"
        val oos = cycle?.chosen?.outOfSample
        val agents = (panel.map { it.substringBefore(':') } + cycle?.phases.orEmpty().map { it.role.label }).filter { it.isNotBlank() }.distinct()
        val tactics = listOf(used?.let { RuleText.describe(it.spec) } ?: strategyId ?: "Manual order (no strategy attached)")
        val analysis = buildList {
            cycle?.research?.let { add("Market regime: ${it.regime}; ATR ${f(it.atrPct, 3)}%; EMA slope ${f(it.slopePct, 3)}%.") }
            cycle?.phases?.forEach { add("${it.role.label}: ${it.text}") }
            panel.forEach { add(it) }
            if (isEmpty()) add("No cycle-level analysis was attached to this order.")
        }
        val recommendations = if (won) listOf("Retain the evidence and monitor the strategy against its realised and out-of-sample record.")
            else listOf("Queue this loss for pair- and strategy-specific Critic review; do not infer strategy failure from one trade.")
        return TradeReport(id, nowMs, symbol, broker, side, strategyId, entryPrice, exitPrice, pnlPct, pnlUsd, exitReason, mode, panel, expected, notes, executionMode.uppercase(), entrySession=entrySession, exitSession=exitSession, strategyVersion=cycle?.strategyVersion,
            probabilityPct = oos?.takeIf { it.trades > 0 }?.winRate?.times(100.0), probabilitySampleTrades = oos?.trades ?: 0,
            responsibleAgents = agents, tactics = tactics, analysis = analysis, recommendations = recommendations)
    }
}
