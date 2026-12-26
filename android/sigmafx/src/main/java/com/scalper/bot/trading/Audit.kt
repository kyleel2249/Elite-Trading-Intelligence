package com.scalper.bot.trading

import com.scalper.bot.agents.CycleDecision
import com.scalper.bot.agents.CycleReport
import com.scalper.bot.agents.Stance
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.history.AuditClassifier
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditRecord
import com.scalper.bot.history.AuditStage
import com.scalper.bot.history.DecisionAudit
import java.util.Locale

/** Short calls the trading code uses to write the decision audit. */
object Audit {
    fun note(
        symbol: String, agent: String, outcome: AuditOutcome, reason: String, stage: AuditStage = AuditStage.GATE,
        mode: String = TradingModeStore.current(), conditions: List<AuditCondition> = emptyList(), flowId: String? = null,
        stateKey: String = ""
    ) = DecisionAudit.record(
        AuditRecord(System.currentTimeMillis(), mode.uppercase(Locale.US), symbol, agent, stage, outcome, reason, conditions, flowId,
            stateKey = stateKey)
    )

    /** A rule or agent refused a signal. */
    fun refused(symbol: String, agent: String, reason: String, mode: String, flowId: String? = DecisionAudit.flowFor(symbol)) =
        note(symbol, agent, AuditOutcome.REJECTED, reason, mode = mode, flowId = flowId, conditions = listOf(AuditCondition(agent, false, reason)))

    fun broken(symbol: String, agent: String, reason: String, mode: String, flowId: String? = null, stage: AuditStage = AuditStage.GATE) =
        note(symbol, agent, AuditOutcome.TECHNICAL_FAILURE, reason, stage, mode, flowId = flowId)

    fun signal(symbol: String, agent: String, reason: String, mode: String, conditions: List<AuditCondition> = emptyList()): String {
        val flow = DecisionAudit.newFlow(symbol)
        note(symbol, agent, AuditOutcome.PASSED, reason, AuditStage.SIGNAL, mode, conditions, flow)
        return flow
    }

    /** One full agent cycle: names who stopped it and records every strategy, analyst and phase. */
    fun cycle(symbol: String, mode: String, report: CycleReport) {
        val conditions = report.phases.map { AuditCondition(it.role.label, null, it.text) } + report.evaluations +
            report.panel?.notes.orEmpty().map {
                AuditCondition("Analyst ${it.agent} ${it.stance}", !(it.veto || it.stance == Stance.OPPOSE), it.reasons.joinToString("; "))
            } +
            report.sessionGate?.reasons.orEmpty().map { AuditCondition("Session policy", report.sessionGate?.allowed, it) }
        val last = report.phases.lastOrNull()?.text ?: "no phase log"
        val panel = report.panel
        val gate = report.sessionGate
        val (agent, outcome, reason) = when {
            report.decision == CycleDecision.TRADE -> Triple("Trader (all agents)", AuditOutcome.PASSED, last)
            report.decision == CycleDecision.HOLD -> Triple("Trader", AuditOutcome.NO_OPPORTUNITY, last)
            report.session == null && report.research == null && last.contains("Outside") -> Triple("Session clock", AuditOutcome.REJECTED, last)
            last.contains("not assigned") -> Triple("Session roster", AuditOutcome.REJECTED, last)
            last.contains("not enough clean candles") -> Triple("Researcher", AuditOutcome.TECHNICAL_FAILURE, last)
            panel != null && !panel.approved -> Triple(
                "Analyst panel: " + panel.notes.filter { it.veto || it.stance == Stance.OPPOSE }.joinToString { it.agent }.ifEmpty { "insufficient support" },
                AuditOutcome.REJECTED, panel.summary
            )
            gate != null && !gate.allowed -> Triple("Session policy", AuditOutcome.REJECTED, gate.reasons.joinToString("; "))
            report.decision == CycleDecision.BLOCKED && report.intent != null -> Triple("Risk guard", AuditOutcome.REJECTED, last)
            report.chosen == null -> Triple("Tester and Breaker", AuditOutcome.NO_OPPORTUNITY, last)
            else -> Triple("Shared strategy library", AuditOutcome.REJECTED, last)
        }
        note(symbol, agent, outcome, reason, AuditStage.EVALUATION, mode, conditions)
    }

    /** Records an order request and what came back. */
    fun order(symbol: String, mode: String, side: String, strategyId: String?, accepted: Boolean, message: String, exchangeOrderId: String?, flow: String, confirmed: Boolean) {
        if (accepted) {
            note(symbol, "Bitget exchange", if (confirmed) AuditOutcome.EXECUTED else AuditOutcome.UNCONFIRMED,
                "$side ${if (confirmed) "filled" else "acknowledged, fill not yet confirmed"}, exchange order ${exchangeOrderId ?: "id not returned"}. $message",
                AuditStage.EXCHANGE, mode, flowId = flow)
        } else {
            val unknown = Regex("NOT resubmitted|may have been placed|uncertain|Outcome unknown", RegexOption.IGNORE_CASE).containsMatchIn(message)
            note(symbol, AuditClassifier.agent(message), if (unknown) AuditOutcome.UNCONFIRMED else AuditClassifier.outcome(message), message,
                AuditStage.ORDER, mode, listOf(AuditCondition("Order accepted for ${strategyId ?: "manual order"}", false, message)), flow)
        }
    }

    /** Every change of a Live order record: submitted, confirmed, protected, rejected, unknown, closed. */
    fun ledger(old: LedgerEntry?, next: LedgerEntry) {
        val flow = DecisionAudit.flowOf(next.clientOrderId)
            ?: (if (old == null) DecisionAudit.flowFor(next.symbol) else null)?.also { DecisionAudit.bind(next.clientOrderId, it) }
            ?: next.clientOrderId.take(12)
        fun step(stage: AuditStage, outcome: AuditOutcome, agent: String, reason: String) =
            note(next.symbol, agent, outcome, reason, stage, next.mode, flowId = flow)
        if (old == null || old.state != next.state) when (next.state) {
            OrderState.PENDING -> step(AuditStage.ORDER, AuditOutcome.PASSED, "Order ledger", "Order intent recorded (${next.side}, ${next.capitalUsd} USDT x${next.leverage}, strategy ${next.strategyId ?: "none"})")
            OrderState.SENT -> step(AuditStage.ORDER, AuditOutcome.PASSED, "Execution router", "Submitted via ${next.route}")
            OrderState.CONFIRMED -> step(AuditStage.EXCHANGE, AuditOutcome.EXECUTED, "Bitget exchange", "Order confirmed, id ${next.exchangeOrderId ?: "not returned"}. ${next.note}")
            OrderState.REJECTED -> step(AuditStage.ORDER, AuditClassifier.outcome(next.note), AuditClassifier.agent(next.note), next.note.ifBlank { "Order rejected" })
            OrderState.AMBIGUOUS -> step(AuditStage.ORDER, AuditOutcome.UNCONFIRMED, "Execution router", next.note.ifBlank { "Outcome unknown" })
            OrderState.CLOSED -> step(AuditStage.EXIT, AuditOutcome.EXECUTED, "Bitget exchange", next.note.ifBlank { "Position closed" })
        }
        if (old == null) return
        if (!old.protectionVerified && next.protectionVerified) step(AuditStage.PROTECTION, AuditOutcome.EXECUTED, "Bitget exchange", next.note.ifBlank { "Stop-loss confirmed" })
        if (next.stopFailures > old.stopFailures) step(AuditStage.PROTECTION, AuditOutcome.TECHNICAL_FAILURE, "Bitget exchange", next.note)
        if (next.tpLevel > old.tpLevel) step(AuditStage.EXIT, AuditOutcome.EXECUTED, "Take-profit ladder", "TP${next.tpLevel} partial close accepted")
    }
}
