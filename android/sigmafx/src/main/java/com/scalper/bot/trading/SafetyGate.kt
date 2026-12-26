package com.scalper.bot.trading

import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.risk.OrderIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import java.time.ZoneOffset

enum class SuspendKind { NONE, TRANSIENT, LATCHED }

data class SuspensionState(val kind: SuspendKind = SuspendKind.NONE, val reason: String = "", val since: Long = 0L) {
    val active: Boolean get() = kind != SuspendKind.NONE
}

data class SafetyCheck(val name: String, val ok: Boolean, val critical: Boolean, val latch: Boolean, val detail: String)

data class SafetyVerdict(val allowed: Boolean, val reasons: List<String>, val checks: List<SafetyCheck>)

data class SafetyContext(
    val intent: OrderIntent?,
    val mode: String,
    val config: RiskConfig,
    val openPositions: Int,
    val openNotionalUsd: Double,
    val symbolNotionalUsd: Double,
    val dataAgeMs: Long?,
    val backendUsable: Boolean,
    val directReady: Boolean,
    val unresolvedOrders: Int,
    val unprotectedPositions: Int,
    val reconcileAgeMs: Long?,
    val hasLivePositions: Boolean,
    val consecutiveOrderFailures: Int
)

/**
 * Independent risk layer, evaluated for every order whatever route carries it. Critical failures automatically suspend
 * new trades: transient ones (stale data, no route, unreconciled orders) lift by themselves once the checks
 * have passed twice in a row; latched ones (missing exchange-side protection, repeated order failures)
 * stay until the user resumes. Open positions are never touched by a suspension: their exchange-side stop-loss and take-profit remain.
 */
object SafetyGate {
    const val MAX_ORDER_FAILURES = 3

    private val _suspension = MutableStateFlow(SuspensionState())
    val suspension: StateFlow<SuspensionState> = _suspension.asStateFlow()
    @Volatile private var cleanStreak = 0

    fun epochDay(): Long = LocalDate.now(ZoneOffset.UTC).toEpochDay()

    /** Restores a latched suspension after a restart. */
    fun restore() {
        TradingSettings.latchedReason?.let { reason ->
            if (reason.startsWith("Order failures:")) {
                _suspension.value = SuspensionState(SuspendKind.LATCHED, reason, System.currentTimeMillis())
            } else {
                // Discard legacy policy latches (loss limits, stop/protection requirements and strategy vetoes).
                TradingSettings.latchedReason = null
            }
        }
    }

    fun dailyRealized(mode: String): Double = TradingSettings.dailyRealized(mode, epochDay())

    /** Records realised PnL and loss streak for performance analytics; neither stops profit-first scalping. */
    fun recordRealized(mode: String, pnlUsd: Double) {
        if (!pnlUsd.isFinite()) return
        TradingSettings.addRealized(mode, epochDay(), pnlUsd)
        TradingSettings.setConsecutiveLosses(mode, if (pnlUsd < 0.0) TradingSettings.consecutiveLosses(mode) + 1 else 0)
    }

    fun engage(kind: SuspendKind, reason: String) {
        val cur = _suspension.value
        if (cur.kind == SuspendKind.LATCHED && kind != SuspendKind.LATCHED) return
        if (cur.kind == kind && cur.reason == reason) return
        _suspension.value = SuspensionState(kind, reason, if (cur.kind == kind) cur.since else System.currentTimeMillis())
        if (kind == SuspendKind.LATCHED) TradingSettings.latchedReason = reason
    }

    /** User-initiated resume. Also clears the loss streak so the same latch does not re-trigger immediately. */
    fun resumeManually() {
        TradingSettings.latchedReason = null
        TradingSettings.setConsecutiveLosses(TradingModeStore.LIVE, 0)
        cleanStreak = 0
        _suspension.value = SuspensionState()
    }

    fun evaluate(c: SafetyContext, apply: Boolean = true): SafetyVerdict {
        val live = c.mode == TradingModeStore.LIVE
        val checks = ArrayList<SafetyCheck>()
        val age = c.dataAgeMs
        checks += SafetyCheck("Market data", !c.directReady || (age != null && age <= c.config.maxPriceAgeMs), true, false,
            if (age == null) "no fresh broker price" else "price is ${age / 1000}s old (limit ${c.config.maxPriceAgeMs / 1000}s)")
        if (live) {
            checks += SafetyCheck("Execution route", c.backendUsable || c.directReady, true, false,
                "backend is down and no direct exchange credentials are saved")
            checks += SafetyCheck("Order reconciliation", c.unresolvedOrders == 0, true, false,
                "${c.unresolvedOrders} order(s) have an unknown outcome")
            val rAge = c.reconcileAgeMs
            checks += SafetyCheck("Position sync", !c.hasLivePositions || (rAge != null && rAge <= 90_000L), true, false,
                "open positions have not been reconciled with the exchange recently")
            checks += SafetyCheck("Order failures", c.consecutiveOrderFailures < MAX_ORDER_FAILURES, true, true,
                "${c.consecutiveOrderFailures} consecutive order failures")
        }
        val realized = dailyRealized(c.mode)
        val streak = TradingSettings.consecutiveLosses(c.mode)
        checks += SafetyCheck("Daily PnL monitor", true, false, false,
            "${"%.2f".format(realized)} USDT realised today; tracked for reporting, not used as a drawdown stop")
        checks += SafetyCheck("Loss-streak monitor", true, false, false,
            "$streak consecutive losses; tracked for reporting, not used to suspend entries")


        if (apply) {
            val failedCritical = checks.filter { !it.ok && it.critical }
            if (failedCritical.isNotEmpty()) {
                cleanStreak = 0
                engage(
                    if (failedCritical.any { it.latch }) SuspendKind.LATCHED else SuspendKind.TRANSIENT,
                    failedCritical.joinToString("; ") { "${it.name}: ${it.detail}" }
                )
            } else {
                cleanStreak++
                if (_suspension.value.kind == SuspendKind.TRANSIENT && cleanStreak >= 2) _suspension.value = SuspensionState()
            }
        }
        val reasons = ArrayList<String>()
        val s = _suspension.value
        if (s.active) reasons += "New trades suspended: ${s.reason}"
        checks.filter { !it.ok }.forEach { reasons += "${it.name}: ${it.detail}" }
        return SafetyVerdict(reasons.isEmpty(), reasons.distinct(), checks)
    }
}
