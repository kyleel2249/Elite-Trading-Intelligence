package com.scalper.bot.trading

/**
 * How strategy-quality checks are applied to automated entries. Pure Kotlin.
 *
 * OPEN: selected setup-quality checks are counted and may be advisory. STRICT: those checks refuse the order.
 * Neither setting can bypass mandatory Live governance: rejection registry, Critic, session evidence quorum, sealed
 * out-of-sample validation, promotion, cost stress and forward-test approval remain blocking for Live orders.
 *
 * Money and integrity protections never go through this object: session hours, news blackout, fresh price, stop and
 * target geometry, liquidation distance, position and exposure limits, duplicate orders, agent Off/Live switches,
 * the risk guard and the safety gate apply in both modes.
 */
enum class EntryPolicyMode { OPEN, STRICT }

object EntryPolicy {
    /** STRICT until [attach] runs, so nothing is relaxed before the owner's saved choice is known. */
    @Volatile var mode: EntryPolicyMode = EntryPolicyMode.STRICT
        private set
    private var save: ((String) -> Unit)? = null
    private val counts = LinkedHashMap<String, Int>()

    val open: Boolean get() = mode == EntryPolicyMode.OPEN

    /** A phone with no saved choice starts in OPEN. */
    @Synchronized
    fun attach(saved: String?, persist: (String) -> Unit) {
        save = persist
        mode = EntryPolicyMode.values().firstOrNull { it.name == saved } ?: EntryPolicyMode.OPEN
    }

    @Synchronized
    fun select(next: EntryPolicyMode) {
        mode = next
        save?.invoke(next.name)
    }

    /** True when [gate] would have refused but OPEN lets the entry continue; the pass-through is counted. */
    @Synchronized
    fun bypass(gate: String): Boolean {
        if (!open) return false
        counts[gate] = (counts[gate] ?: 0) + 1
        return true
    }

    /** Checks passed through since the app started, most frequent first. */
    @Synchronized
    fun passedThrough(): List<Pair<String, Int>> = counts.entries.sortedByDescending { it.value }.map { it.key to it.value }

    @Synchronized
    fun reset() {
        mode = EntryPolicyMode.STRICT
        save = null
        counts.clear()
    }
}
