package com.scalper.bot.agents

import com.scalper.bot.trading.Evidence
import com.scalper.bot.trading.EvidenceClass
import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.Backtester
import com.scalper.bot.strategy.Series
import com.scalper.bot.strategy.StrategySpec

data class Attempt(val change: CriticChange, val adopted: Boolean, val verdict: String)

data class LabResult(val attempts: List<Attempt>, val adopted: StrategySpec?, val note: String)

/**
 * Works on a strategy behind a losing trade: rewrites one rule at a time, chaining improvements, until a version
 * passes ordinary-cost in-sample/out-of-sample gates or no further single-rule change helps. Every rejected
 * version goes to the ledger, so the next session explores different rewrites.
 */
object CriticLab {
    const val MAX_ROUNDS = 1
    const val MAX_EXPERIMENTS_PER_LOSS = 3

    fun improve(
        series: Series,
        spec: StrategySpec,
        symbol: String,
        book: StrategyBook,
        ledger: HypothesisLedger,
        nowMs: Long,
        gates: Gates = Gates(),
        cfg: BacktestConfig = BacktestConfig(),
        realLossTimes: List<Long> = emptyList(),
        rejected: ((String) -> Unit)? = null,
        session: String? = null
    ): LabResult {
        val research = AgentCycle.research(series)
        val designSize = series.size
        if (research == null || designSize < 120) return LabResult(emptyList(), null, "Not enough clean candles to rewrite.")
        val regime = research.regime.name
        val sessionPrefix = session?.takeIf { it in setOf("NEW_YORK", "LONDON", "ASIA") }?.plus(":")
        val scopedSpec = if (sessionPrefix != null && !spec.id.startsWith(sessionPrefix)) spec.copy(id = sessionPrefix + spec.id) else spec
        val design = series.slice(0, designSize)
        val isEnd = (design.size * gates.inSampleFraction).toInt()
        val attempts = ArrayList<Attempt>()
        var current = scopedSpec
        // Permanent Critic record: one dossier per attempt (see CriticRecord). Never affects the outcome.
        fun record(change: CriticChange, approved: Boolean, stage: String, verdict: String) = CriticRecord.rewrite(
            series, design.size, isEnd, current, spec.id, change, cfg, approved, stage, verdict, book, symbol, session, regime, nowMs
        )
        repeat(MAX_ROUNDS) {
            val change = Critic.rewrite(design, current, cfg, isEnd, ledger, symbol, regime, nowMs, realLossTimes, rejected)
                ?: return LabResult(attempts, null, "No further single-rule rewrite improves ${current.id} on this data.")
            val (passed, failed) = AgentCycle.evaluate(design, listOf(change.newSpec), gates, cfg)
            if (passed.isEmpty()) {
                val why = failed.firstOrNull()?.second ?: "failed gates"
                val isR = Backtester.run(design, change.newSpec, cfg, 0, isEnd)
                val findings = AgentCycle.gateFindings(isR, Backtester.run(design, change.newSpec, cfg, isEnd, design.size), gates)
                val stage = if (Evidence.classify(findings) == EvidenceClass.INSUFFICIENT_EVIDENCE) "INCONCLUSIVE" else "CRITIC"
                ledger.record(change.newSpec, symbol, regime, stage, why, change.parentId, nowMs, findings = findings)
                attempts += Attempt(change, false, "Failed gates: $why")
                record(change, false, "OUT_OF_SAMPLE_GATES", why)
            } else {
                book.register(change.newSpec, Backtester.run(design, change.newSpec, cfg, 0, isEnd))
                attempts += Attempt(change, true, "Passed ordinary-cost in-sample/out-of-sample gates.")
                record(change, true, "APPROVED", "Passed ordinary-cost in-sample/out-of-sample gates")
                return LabResult(attempts, change.newSpec, "Adopted ${change.newSpec.id}.")
            }
            current = change.newSpec
        }
        return LabResult(attempts, null, "Still not good enough after $MAX_ROUNDS rewrites; it will be retried.")
    }

    /** For losses that came from the fixed indicator library: the agent-authored ideas closest to working on this market. */
    fun seeds(series: Series, count: Int = 3, cfg: BacktestConfig = BacktestConfig(), session: String? = null): List<StrategySpec> {
        val research = AgentCycle.research(series) ?: return emptyList()
        val designSize = series.size
        val design = series.slice(0, designSize)
        return AgentCycle.generate(research)
            .map { it to Backtester.run(design, it, cfg) }
            .filter { it.second.trades >= 8 }
            .sortedByDescending { it.second.profitFactor }
            .take(count.coerceAtMost(MAX_EXPERIMENTS_PER_LOSS))
            .map { pair ->
                val prefix = session?.takeIf { it in setOf("NEW_YORK", "LONDON", "ASIA") }
                pair.first.copy(id = prefix?.let { "$it:${pair.first.id}" } ?: pair.first.id)
            }
    }
}
