package com.scalper.bot.agents

import com.scalper.bot.strategy.StrategySpec

/** Notified as the agents develop, rewrite and approve ideas. Discards are reported by [HypothesisLedger]. */
interface IdeaObserver {
    fun authored(symbol: String, regime: String, specs: List<StrategySpec>)
    fun rewritten(symbol: String, change: CriticChange, adopted: Boolean, verdict: String)
    fun approved(symbol: String, spec: StrategySpec, verdict: String)

    /** An idea that may trade or be watched while evidence builds. It is not an approval. */
    fun observing(symbol: String, spec: StrategySpec, verdict: String) {}
}

object RuleText {
    fun describe(s: StrategySpec): String {
        val long = s.longEntry.joinToString(" AND ") { "${it.left} ${it.op} ${it.right}" }.ifEmpty { "never" }
        val short = s.shortEntry.joinToString(" AND ") { "${it.left} ${it.op} ${it.right}" }.ifEmpty { "never" }
        return "${s.id} | LONG when $long | SHORT when $short | TP ${"%.2f".format(java.util.Locale.US, s.tpPct)}% " +
            "SL ${"%.2f".format(java.util.Locale.US, s.slPct)}% | max ${s.maxBars} bars"
    }
}
