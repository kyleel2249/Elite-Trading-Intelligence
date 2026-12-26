package com.scalper.bot.history

/** Which family of check stopped a signal. */
enum class BlockKind(val label: String) {
    PERMISSION("Permission"), SESSION("Session"), RISK("Risk"), STRATEGY("Strategy"),
    EXCHANGE("Exchange or connection"), NO_SETUP("No setup"), OTHER("Other")
}

data class BlockGroup(val kind: BlockKind, val check: String, val count: Int, val latest: AuditRecord)

/** Turns the decision audit into a plain answer to "why was there no trade?". */
object BlockedSignals {
    private fun has(text: String, vararg words: String) = words.any { text.contains(it, ignoreCase = true) }

    fun kind(r: AuditRecord): BlockKind {
        val text = "${r.agent} ${r.reason}"
        return when {
            r.outcome == AuditOutcome.NO_OPPORTUNITY -> BlockKind.NO_SETUP
            // An ended setup is a strategy result, even when its reason mentions a retest "window".
            r.agent == "MTF strategy setup" -> BlockKind.STRATEGY
            has(text, "agent permission", "order skill") -> BlockKind.PERMISSION
            r.outcome == AuditOutcome.TECHNICAL_FAILURE || r.outcome == AuditOutcome.UNCONFIRMED -> BlockKind.EXCHANGE
            has(text, "session", "weekend", "window", "blackout") -> BlockKind.SESSION
            has(text, "risk", "exposure", "position limit", "position rules", "correlation", "daily loss", "capital") -> BlockKind.RISK
            has(text, "strategy", "governance", "critic", "council", "ranking", "panel", "analyst", "evidence") -> BlockKind.STRATEGY
            else -> BlockKind.OTHER
        }
    }

    /** Newest first within each count, largest count first. "No setup" is listed last because nothing was blocked. */
    fun summarise(records: List<AuditRecord>, mode: String): List<BlockGroup> =
        records.asSequence()
            .filter { it.mode.equals(mode, true) }
            .filter { it.outcome != AuditOutcome.PASSED && it.outcome != AuditOutcome.EXECUTED }
            .groupBy { kind(it) to it.agent }
            .map { (k, rows) -> BlockGroup(k.first, k.second, rows.sumOf { it.repeats }, rows.maxByOrNull { it.atMs }!!) }
            .sortedWith(compareBy<BlockGroup> { it.kind == BlockKind.NO_SETUP }.thenByDescending { it.count }.thenByDescending { it.latest.atMs })
}
