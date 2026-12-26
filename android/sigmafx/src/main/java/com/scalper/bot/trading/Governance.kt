package com.scalper.bot.trading

import com.scalper.bot.AppGraph
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.StrategyStatus
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditStage
import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.strategy.StrategyCodec

/**
 * The single approval gate in front of every strategy order, whichever bot or agent sent it and in either account.
 * Manual orders placed by hand are not strategy orders and are not judged here.
 * Governance and approval gates are removed: the verdict is still computed and written to the decision audit so strategies can
 * be analysed, but it never refuses an order.
 */
@Suppress("UNUSED_PARAMETER")
internal fun mustRefuseGovernance(mode: String, passed: Boolean, openPolicyBypassed: Boolean): Boolean = false

object Governance {
    /** Null for a manual order, otherwise the checks that were run. The caller refuses the order unless [GovernanceVerdict.passed]. */
    fun review(intent: OrderIntent, strategyId: String?, mode: String): GovernanceVerdict? {
        val ballot = OrderBallots.take(intent.symbol)
        if (strategyId == null && ballot == null) return null
        val live = mode == TradingModeStore.LIVE
        val id = strategyId ?: "unnamed strategy"
        val checks = ArrayList<GovernanceCheck>()
        val fingerprint = strategyId?.let { AppGraph.strategyBook.get(it)?.spec }?.let { StrategyCodec.fingerprint(it) }
        val dept = if (strategyId != null && strategyId.startsWith("DEPT:")) DeptTradeCodec.parseStrategyId(strategyId)?.first else null

        // 1. Rejected strategies stay rejected until the user releases them.
        val rejection = listOfNotNull(
            fingerprint?.let { RejectedRegistry.blocked(RejectedRegistry.specKey(it), live) },
            dept?.let { RejectedRegistry.blocked(RejectedRegistry.pairKey(it, intent.symbol), live) }
        ).firstOrNull()
        checks += GovernanceCheck("Rejected-strategy registry", rejection == null,
            rejection?.let { "rejected by ${it.source}: ${it.reason}" } ?: "$id is not rejected")

        // 2. The Critic looks at the strategy's own record before it may trade.
        val recent = AppGraph.hub.fullJournal().filter { it.strategyId == strategyId && it.executionMode.equals(mode, ignoreCase = true) }
            .sortedBy { it.atMs }.takeLast(8).map { it.pnlUsd < 0.0 }
        checks += CriticGate.review(CriticInput(
            demoted = strategyId != null && AppGraph.strategyBook.isDemoted(strategyId),
            recentLosses = recent,
            lossAwaitingReview = com.scalper.bot.agents.LossQueue.hasPending(strategyId)
        ))

        // 3. Mandatory evidence-family vote.
        if (ballot == null) checks += GovernanceCheck("Evidence ballot", false, "no evidence-family ballot was attached to this order")
        else checks += ballot.check(SessionRuntime.current()?.name)

        // 4. Live needs independent out-of-sample and cost-stress proof, promotion and a passing forward test.
        if (live) checks += liveApproval(intent, strategyId, dept)
        return GovernanceVerdict(checks)
    }

    private fun liveApproval(intent: OrderIntent, strategyId: String?, dept: TradingDept?): List<GovernanceCheck> = when {
        strategyId != null && DayStyle.owns(strategyId) ->
            listOf(GovernanceCheck("Live approval", true, "Day-style bots trade Live"))
        dept != null -> {
            val why = PromotionGate.liveRefusal(DeptRecords.trades, dept, intent.symbol)
            listOf(GovernanceCheck("Live approval: ordinary-cost validation and forward test", why == null, why ?: "all passed"))
        }
        strategyId != null && strategyId.startsWith("FXBR:") ->
            // FX retest orders are additionally refused by the router unless a fresh session-approved evidence record exists.
            listOf(GovernanceCheck("Live approval: Retest session evidence", true, "verified by the execution router"))
        else -> {
            val status = strategyId?.let { AppGraph.strategyBook.get(it)?.status }
            val proven = status == StrategyStatus.PROVEN
            listOf(GovernanceCheck("Live approval: ordinary-cost strategy validation and realised forward proof", proven,
                if (proven) "strategy passed ordinary-cost in-sample/out-of-sample validation and realised performance review"
                else "strategy has not yet earned PROVEN status through realised forward performance"))
        }
    }

    fun auditConditions(v: GovernanceVerdict) = v.checks.map { AuditCondition(it.name, it.passed, it.detail) }

    /** Writes the verdict to the decision audit. */
    fun audit(intent: OrderIntent, strategyId: String?, mode: String, v: GovernanceVerdict) {
        Audit.note(intent.symbol, "Governance (Critic, rejected registry, evidence vote)",
            if (v.passed) AuditOutcome.PASSED else AuditOutcome.REJECTED,
            if (v.passed) "Approved ${strategyId ?: "order"}: all ${v.checks.size} checks passed" else "Refused ${strategyId ?: "order"}: " + v.reasons.joinToString(" | "),
            AuditStage.GATE, mode, auditConditions(v), com.scalper.bot.history.DecisionAudit.flowFor(intent.symbol))
    }
}
