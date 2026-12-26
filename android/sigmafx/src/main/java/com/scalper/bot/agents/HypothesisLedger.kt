package com.scalper.bot.agents

import com.scalper.bot.strategy.StrategyCodec
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.Evidence
import com.scalper.bot.trading.EvidenceClass
import com.scalper.bot.trading.Finding
import com.scalper.bot.trading.IdeaExplainer
import com.scalper.bot.trading.RejectedRegistry
import com.scalper.bot.strategy.StrategySpec

data class LedgerEntry(
    val fingerprint: String,
    val specId: String,
    val symbol: String,
    val regime: String,
    val stage: String,       // GATES | CRITIC | INCONCLUSIVE | BREAKER | DEMOTED
    val reason: String,
    val atMs: Long,
    val parentId: String? = null,
    val session: String = "UNKNOWN",
    /** The filters that stopped the idea, with what each measured. Empty for entries saved by older builds. */
    val findings: List<Finding> = emptyList()
) {
    /** Thin data and measured failure are kept apart; older entries are classified from their stage and wording. */
    val evidence: EvidenceClass
        get() = when {
            stage == "INCONCLUSIVE" || HypothesisLedger.isInconclusive(reason) -> EvidenceClass.INSUFFICIENT_EVIDENCE
            findings.isNotEmpty() -> Evidence.classify(findings)
            reason.split("; ").all { " trades " in it && " < " in it } -> EvidenceClass.INSUFFICIENT_EVIDENCE
            else -> EvidenceClass.FAILED
        }

    fun explain(idea: String = specId): List<String> =
        IdeaExplainer.explain(idea, "$symbol ($regime)", stage, evidence, findings, reason)
}

/**
 * Every failed idea lands here. Proposing agents check it first so the same bad idea is not tested twice.
 * An entry blocks re-testing for the same symbol and market regime until it expires (default 30 days),
 * because an idea that fails in one regime may be fine in another and old verdicts should not last forever.
 */
class HypothesisLedger(
    private val ttlMs: Long = Long.MAX_VALUE,
    private val cap: Int = 100000,
    /** How long a verdict about the current candle window stands before the idea is tested again on newer data. */
    private val retestAfterMs: Long = RETEST_AFTER_MS
) {
    companion object {
        /** Four new 15m candles. A gate or rewrite failure only describes the data it was measured on. */
        const val RETEST_AFTER_MS = 60 * 60_000L
        private val WINDOW_STAGES = setOf("GATES", "CRITIC", "INCONCLUSIVE")

        fun isInconclusive(reason: String): Boolean = RejectedRegistry.isInconclusive(reason)
    }

    /** Window verdicts and inconclusive tests (including ones saved by older builds) expire; real failures use [ttlMs]. */
    private fun active(e: LedgerEntry, nowMs: Long): Boolean =
        nowMs - e.atMs < if (e.stage in WINDOW_STAGES || isInconclusive(e.reason)) minOf(ttlMs, retestAfterMs) else ttlMs

    private val items = ArrayList<LedgerEntry>()

    /** Receives every newly discarded idea with its full rules, for the permanent record. */
    @Volatile var listener: ((LedgerEntry, StrategySpec) -> Unit)? = null

    /** Receives every verdict that is stored, re-tests included, so the reporting ledger never misses a change. */
    @Volatile var onVerdict: ((LedgerEntry) -> Unit)? = null

    /** On in the app: Breaker failures and demotions become permanent rejections in the [RejectedRegistry]. */
    @Volatile var permanentRejections = false

    private fun sessionOf(spec: StrategySpec): String = spec.id.substringBefore(":").takeIf { it in setOf("NEW_YORK","LONDON","ASIA") } ?: "UNKNOWN"

    @Synchronized
    fun record(spec: StrategySpec, symbol: String, regime: String, stage: String, reason: String, parentId: String?, nowMs: Long, sessionOverride: String? = null, findings: List<Finding> = emptyList()) {
        val fp = StrategyCodec.fingerprint(spec)
        val session = sessionOf(spec).takeIf { it != "UNKNOWN" } ?: sessionOverride?.takeIf { it in setOf("NEW_YORK", "LONDON", "ASIA") } ?: "UNKNOWN"
        fun same(it: LedgerEntry) = it.fingerprint == fp && it.symbol == symbol && it.regime == regime && it.session == session
        val previous = items.lastOrNull { same(it) }
        // A standing verdict is kept. An expired one is replaced, and so is a window verdict that a final failure overrides.
        val overrides = stage !in WINDOW_STAGES && previous?.stage in WINDOW_STAGES
        if (previous != null && !overrides && (active(previous, nowMs) || nowMs < previous.atMs)) return
        val entry = LedgerEntry(fp, spec.id, symbol, regime, stage, reason.take(300), nowMs, parentId, session, findings)
        // Failing the Breaker, or being demoted on real results, is final: the idea may not return under another symbol or regime.
        if (permanentRejections && !EntryPolicy.open && (stage == "BREAKER" || stage == "DEMOTED")) RejectedRegistry.reject(RejectedRegistry.specKey(fp), "$stage: ${reason.take(200)}", spec.id, liveOnly = false, nowMs = nowMs)
        items.removeAll { same(it) }
        items += entry
        onVerdict?.invoke(entry)
        // Re-testing the same idea on newer candles is not a newly discarded idea.
        if (previous == null || overrides) listener?.invoke(entry, spec)
        while (items.size > cap) items.removeAt(0)
    }

    @Synchronized
    fun isKnownBad(spec: StrategySpec, symbol: String, regime: String, nowMs: Long, sessionOverride: String? = null): LedgerEntry? {
        val fp = StrategyCodec.fingerprint(spec)
        val session = sessionOf(spec).takeIf { it != "UNKNOWN" } ?: sessionOverride?.takeIf { it in setOf("NEW_YORK", "LONDON", "ASIA") } ?: "UNKNOWN"
        RejectedRegistry.get(RejectedRegistry.specKey(fp))?.let {
            return LedgerEntry(fp, spec.id, symbol, regime, "REJECTED", it.reason, it.atMs, null, session)
        }
        return items.lastOrNull { it.fingerprint == fp && it.symbol == symbol && it.regime == regime && it.session == session && active(it, nowMs) }
    }

    /** How many ideas of this family failed recently in this symbol/regime (used by the Skeptic). */
    @Synchronized
    fun siblingFailures(family: String, symbol: String, regime: String, nowMs: Long, session: String? = null): Int =
        items.count { it.fingerprint.startsWith("$family|") && it.symbol == symbol && it.regime == regime && (session == null || it.session == session) && it.stage != "INCONCLUSIVE" && !isInconclusive(it.reason) && active(it, nowMs) }

    @Synchronized fun entries(): List<LedgerEntry> = items.toList()

    @Synchronized
    fun restore(list: List<LedgerEntry>) {
        items.clear()
        items.addAll(list.takeLast(cap))
    }
}
