package com.scalper.bot.trading

import com.scalper.bot.agents.SessionGate
import com.scalper.bot.agents.TradingSession
import java.util.concurrent.ConcurrentHashMap

data class RetestSessionApproval(
    val session: TradingSession,
    val gate: SessionGate,
    val strategyVersion: String,
    val observedAtMs: Long
)

/** Short-lived evidence hand-off from the retest scanner to the one live order it just approved. */
object RetestSessionApprovals {
    private val approvals = ConcurrentHashMap<String, RetestSessionApproval>()
    fun put(symbol: String, approval: RetestSessionApproval) { approvals[symbol] = approval }
    fun take(symbol: String, nowMs: Long = System.currentTimeMillis()): RetestSessionApproval? {
        val item = approvals.remove(symbol) ?: return null
        return item.takeIf { nowMs >= it.observedAtMs && nowMs - it.observedAtMs <= 30_000L }
    }
}
