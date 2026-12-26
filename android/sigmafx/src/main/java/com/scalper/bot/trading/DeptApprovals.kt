package com.scalper.bot.trading

import com.scalper.bot.agents.TradingSession
import java.util.concurrent.ConcurrentHashMap

data class DeptApproval(val strategyId: String, val side: String, val session: TradingSession, val observedAtMs: Long)

/** Short-lived, single-use hand-off from a department scan to the one live order it just approved. */
object DeptApprovals {
    const val MAX_AGE_MS = 30_000L
    private val approvals = ConcurrentHashMap<String, DeptApproval>()

    fun isDepartmentId(strategyId: String?): Boolean = strategyId?.startsWith("DEPT:") == true

    fun put(symbol: String, approval: DeptApproval) { approvals[symbol] = approval }
    fun take(symbol: String): DeptApproval? = approvals.remove(symbol)

    /** Why [approval] does not cover this order, or null when it does. */
    fun refusal(approval: DeptApproval?, strategyId: String?, side: String, current: TradingSession?, nowMs: Long): String? = when {
        approval == null -> "no fresh department signal is attached."
        approval.strategyId != strategyId || approval.side != side -> "the signal does not match this bot and side."
        nowMs - approval.observedAtMs !in 0..MAX_AGE_MS -> "the signal is older than ${MAX_AGE_MS / 1000} seconds."
        approval.session != current -> "the session changed after the signal."
        else -> null
    }
}
