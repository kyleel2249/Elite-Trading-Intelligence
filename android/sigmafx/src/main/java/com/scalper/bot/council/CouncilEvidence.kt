package com.scalper.bot.council

import com.scalper.bot.agents.TradeReport
import com.scalper.bot.history.EventType
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.trading.DeptBacktester
import com.scalper.bot.trading.DeptTrade
import com.scalper.bot.trading.DeptTradeCodec
import com.scalper.bot.trading.LedgerEntry
import com.scalper.bot.trading.OrderState

/** Turns the app's records into council evidence. Pure Kotlin. */
object CouncilEvidence {
    private val BLOCK = Regex("BLOCK|VETO|REJECT")
    private val STANCE = Regex("""^(.+?): (SUPPORT|OPPOSE|ABSTAIN)\b""")
    /** The journal records the gross price move; entry and exit fees are taken off so results compare with department records. */
    private const val ROUND_TRIP_COST_PCT = DeptBacktester.FEE_PCT_PER_SIDE * 2
    private val EXECUTION_SESSIONS = setOf("ASIA", "LONDON", "NEW_YORK")

    fun fromDepartment(t: DeptTrade) = CouncilTrade(
        t.atMs, CouncilSubjects.department(t.dept, t.symbol), t.symbol, t.live, t.netPct, t.session,
        faults = buildList {
            if (t.live && t.session == "Off-session") add("Live trade recorded while the FX market was closed")
            if (t.tags.isEmpty()) add("no signal inputs recorded")
        }
    )

    /** Journal trades of non-department strategies; department results come from their own records, which include costs. */
    fun fromJournal(r: TradeReport): CouncilTrade? {
        val id = r.strategyId
        if (id != null && DeptTradeCodec.parseStrategyId(id) != null) return null
        val live = r.executionMode.equals("LIVE", ignoreCase = true)
        val faults = buildList {
            if (live && id == null) add("Live trade without an attached strategy")
            if (live && r.entrySession != "UNKNOWN" && r.entrySession !in EXECUTION_SESSIONS) add("Live entry outside a recognised trading session")
            if (r.dataMode == "SIMULATED") add("traded on simulated data")
        }
        val panel = r.panel.mapNotNull { line -> STANCE.find(line)?.let { it.groupValues[1] to it.groupValues[2] } }.toMap()
        return CouncilTrade(r.atMs, CouncilSubjects.strategy(id ?: "manual", r.symbol), r.symbol, live, r.pnlPct - ROUND_TRIP_COST_PCT, r.entrySession, faults, panel)
    }

    fun fromOrder(e: LedgerEntry): CouncilDecision {
        val kind = when (e.state) {
            OrderState.CONFIRMED, OrderState.CLOSED -> DecisionKind.APPROVED
            OrderState.REJECTED -> DecisionKind.REJECTED
            else -> DecisionKind.UNRESOLVED
        }
        val reason = if (kind == DecisionKind.APPROVED) "order accepted (${e.strategyId ?: "manual"})" else e.note.ifBlank { e.state.name }
        return CouncilDecision(e.createdAt, e.symbol, kind, reason, e.mode.equals("live", ignoreCase = true))
    }

    /** Disapprovals and approvals recorded by the agents themselves, before any order existed. */
    fun fromEvent(e: JournalEvent): CouncilDecision? = when {
        // A scan summary lists many pairs and is not itself a decision.
        e.summary.contains("[DEPT SCAN]") -> null
        e.type == EventType.DISCARDED || e.type == EventType.VETOED -> CouncilDecision(e.atMs, e.symbol, DecisionKind.REJECTED, e.summary, false)
        e.type == EventType.APPROVED -> CouncilDecision(e.atMs, e.symbol, DecisionKind.APPROVED, e.summary, false)
        e.type == EventType.ACTIVITY && BLOCK.containsMatchIn(e.summary.substringBefore(']')) && e.summary.contains('[') ->
            CouncilDecision(e.atMs, e.symbol, DecisionKind.REJECTED, e.summary, false)
        else -> null
    }
}
