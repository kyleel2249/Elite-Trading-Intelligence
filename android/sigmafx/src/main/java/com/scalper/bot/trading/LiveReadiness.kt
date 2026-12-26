package com.scalper.bot.trading

/** One line of the Live checklist. */
data class ReadinessCheck(val label: String, val ok: Boolean, val detail: String)

/** The single GBPUSD MTF strategy is always the only strategy candidate; readiness is operational, not a strategy score. */
data class LivePairStatus(val dept: TradingDept, val symbol: String, val refusal: String?) {
    val eligible: Boolean get() = refusal == null
}

data class LiveReadinessReport(val checks: List<ReadinessCheck>, val pairs: List<LivePairStatus>) {
    val eligiblePairs: Int get() = 1
    val ready: Boolean get() = checks.all { it.ok }

    val headline: String
        get() {
            val open = checks.count { !it.ok }
            return if (ready) {
                "Ready: GBPUSD Multi-Timeframe Strategy can submit a qualifying GBPUSDUSDT order."
            } else {
                "Not trading Live: $open operational item(s) to fix."
            }
        }
}

/**
 * Operational readiness only. It does not require phone-held exchange keys, device execution, a strategy promotion,
 * a market-context provider or a session-clock approval. The MTF strategy itself decides whether an entry exists.
 */
object LiveReadiness {
    fun evaluate(
        @Suppress("UNUSED_PARAMETER") nowMs: Long,
        accountLive: Boolean,
        autoRunning: Boolean,
        serverMode: String?,
        serverBlocker: String?,
        @Suppress("UNUSED_PARAMETER") hasKeys: Boolean,
        @Suppress("UNUSED_PARAMETER") phoneExecution: Boolean,
        suspension: String?,
        @Suppress("UNUSED_PARAMETER") pairs: List<LivePairStatus>
    ): LiveReadinessReport {
        val checks = listOf(
            ReadinessCheck("Live account selected", accountLive,
                if (accountLive) "Real orders may be sent" else "Select LIVE mode"),
            ReadinessCheck("Auto switch on", autoRunning,
                if (autoRunning) "The MTF scanner is running" else "Turn Auto on to start the strategy"),
            ReadinessCheck("Server Live mode", serverMode == "live" && serverBlocker == null, when {
                serverMode == null -> "The backend has not answered yet"
                serverMode != "live" -> "The backend reports $serverMode mode"
                serverBlocker != null -> serverBlocker
                else -> "The backend reports Live and ready"
            }),
            ReadinessCheck("No operational suspension", suspension == null,
                suspension ?: "Execution route and order reconciliation are clear"),
            ReadinessCheck("Strategy authority", true,
                "GBPUSD Multi-Timeframe Strategy is the sole source of new-entry decisions")
        )
        val solePair = LivePairStatus(TradingDept.DAY, TradingUniverse.ONLY_SYMBOL, null)
        return LiveReadinessReport(checks, listOf(solePair))
    }
}
