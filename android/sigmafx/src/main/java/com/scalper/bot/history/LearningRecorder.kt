package com.scalper.bot.history

import com.scalper.bot.agents.CriticChange
import com.scalper.bot.agents.IdeaObserver
import com.scalper.bot.agents.LedgerEntry
import com.scalper.bot.agents.RuleText
import com.scalper.bot.strategy.StrategyCodec
import com.scalper.bot.strategy.StrategySpec
import com.scalper.bot.trading.EvidenceClass
import java.io.File

/** Writes the agents' learning into the journal. Each idea is announced as new only once per symbol. */
class LearningRecorder(private val seenFile: File, private val sink: (JournalEvent) -> Unit, private val book: HypothesisBook? = null, private val now: () -> Long = System::currentTimeMillis) : IdeaObserver {
    private val seen: HashSet<String> by lazy { HashSet(if (seenFile.isFile) seenFile.readLines() else emptyList()) }

    @Synchronized
    private fun unseen(keys: List<Pair<String, StrategySpec>>): List<StrategySpec> {
        val fresh = keys.filter { seen.add(it.first) }
        if (fresh.isNotEmpty()) {
            seenFile.parentFile?.mkdirs()
            seenFile.appendText(fresh.joinToString("") { it.first.replace('\n', ' ') + "\n" })
        }
        return fresh.map { it.second }
    }

    private fun key(kind: String, symbol: String, spec: StrategySpec) = "$kind|$symbol|${StrategyCodec.fingerprint(spec)}"

    override fun authored(symbol: String, regime: String, specs: List<StrategySpec>) {
        specs.forEach { note(symbol, it, IdeaVerdict.GENERATED) }
        val fresh = unseen(specs.map { key("new", symbol, it) to it })
        if (fresh.isNotEmpty()) sink(JournalEvent(now(), EventType.NEW_IDEA, symbol, "${fresh.size} new ideas developed ($regime)", fresh.map(RuleText::describe)))
    }

    override fun rewritten(symbol: String, change: CriticChange, adopted: Boolean, verdict: String) {
        note(symbol, change.newSpec, IdeaVerdict.GENERATED)
        val losers = change.targeted.joinToString(", ") { "${it.side} ${"%.2f".format(java.util.Locale.US, it.pct)}% ${it.exit}" }
        sink(
            JournalEvent(
                now(), EventType.REWRITE, symbol, "Critic rewrote ${change.ruleDescription} of ${change.parentId}: ${if (adopted) "kept" else "rejected"}",
                listOf(
                    "old rule: ${change.before}", "rewritten rule: ${change.after}",
                    "new strategy: ${RuleText.describe(change.newSpec)}",
                    "losing trades examined: $losers", "losers avoided: ${change.avoidedLosers}",
                    "backtest profit factor: ${"%.2f".format(java.util.Locale.US, change.pfBefore)} -> ${"%.2f".format(java.util.Locale.US, change.pfAfter)}",
                    "verdict: $verdict"
                )
            )
        )
    }

    private fun note(symbol: String, spec: StrategySpec, verdict: IdeaVerdict) {
        book?.add(IdeaRecord(now(), symbol, StrategyCodec.fingerprint(spec), verdict))
    }

    /** Copies one agent-ledger verdict into the reporting ledger. */
    fun evaluated(e: LedgerEntry) {
        val verdict = if (e.evidence == EvidenceClass.INSUFFICIENT_EVIDENCE) IdeaVerdict.INSUFFICIENT else IdeaVerdict.FAILED
        book?.add(IdeaRecord(e.atMs, e.symbol, e.fingerprint, verdict, e.findings))
    }

    override fun observing(symbol: String, spec: StrategySpec, verdict: String) {
        note(symbol, spec, IdeaVerdict.OBSERVATION)
        announce(symbol, spec, "Idea under observation: ${spec.id}", verdict, "watch")
    }

    private fun announce(symbol: String, spec: StrategySpec, title: String, verdict: String, kind: String) {
        if (unseen(listOf(key(kind, symbol, spec) to spec)).isNotEmpty()) {
            sink(JournalEvent(now(), EventType.APPROVED, symbol, title, listOf(RuleText.describe(spec), verdict)))
        }
    }

    override fun approved(symbol: String, spec: StrategySpec, verdict: String) {
        note(symbol, spec, IdeaVerdict.APPROVED)
        announce(symbol, spec, "Idea approved: ${spec.id}", verdict, "ok")
    }

    fun discarded(e: LedgerEntry, rules: String) {
        sink(
            JournalEvent(
                e.atMs, EventType.DISCARDED, e.symbol, "Discarded at ${e.stage}: ${e.specId}",
                listOfNotNull("rules: $rules", "verdict: ${e.evidence.headline}", "reason: ${e.reason}", "market regime: ${e.regime}", e.parentId?.let { "rewritten from: $it" }) +
                    e.explain()
            )
        )
    }
}
