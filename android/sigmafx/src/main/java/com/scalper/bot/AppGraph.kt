package com.scalper.bot

import android.content.Context
import com.scalper.bot.accounting.LiveAccounting
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.agents.AgentStore
import com.scalper.bot.agents.JournalArchive
import com.scalper.bot.agents.LossQueue
import com.scalper.bot.agents.PendingLoss
import com.scalper.bot.agents.TradeContexts
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.LiveCloseRecorder
import com.scalper.bot.trading.PureStrategy
import com.scalper.bot.trading.SessionReportCenter
import com.scalper.bot.agents.RuleText
import com.scalper.bot.history.Hypotheses
import com.scalper.bot.history.HypothesisBook
import com.scalper.bot.history.LearningRecorder
import com.scalper.bot.trading.SessionStore
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.history.EventType
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.agents.FloorEventKind
import com.scalper.bot.agents.CycleDecision
import com.scalper.bot.agents.AgentsHub
import com.scalper.bot.agents.HypothesisLedger
import com.scalper.bot.agents.StrategyBook
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.desk.DeskRuntime
import com.scalper.bot.data.SecureStore
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.risk.RiskGuard
import com.scalper.bot.trading.AutoTradeController
import com.scalper.bot.trading.ExecutionRouter
import com.scalper.bot.trading.IntelligenceRefreshWorker
import com.scalper.bot.trading.PureStrategyStore
import java.io.File

/** Tiny service locator so existing Compose screens can reach shared services without a DI framework. */
object AppGraph {
    @Volatile var secureStore: SecureStore? = null
        private set
    val riskGuard: RiskGuard = RiskGuard(bypass = { PureStrategyStore.enabled }) // gateway off during a Pure Strategy Test
    val liveRiskGuard: RiskGuard = RiskGuard() // Independent Live account risk ledger
    fun riskGuardFor(mode: String): RiskGuard = if (mode == TradingModeStore.LIVE) liveRiskGuard else riskGuard
    val strategyBook: StrategyBook = StrategyBook()
    val ledger: HypothesisLedger = HypothesisLedger()
    val hub: AgentsHub = AgentsHub(strategyBook, ledger, riskGuard, liveRiskGuard)

    @Volatile private var storeAttached = false

    fun init(context: Context) {
        com.scalper.bot.agents.SkillRegistry.initialize(context.applicationContext)
        AuthRepository.init(context)
        TradingModeStore.init(context)
        PureStrategyStore.init(context)
        com.scalper.bot.trading.AgentControls.init(context)
        com.scalper.bot.trading.AgentVoteStore.init(context)
        SessionStore.init(context)
        if (secureStore == null) secureStore = SecureStore(context)
        if (!storeAttached) {
            storeAttached = true
            TradeHistory.init(context)
            val book = HypothesisBook(File(context.applicationContext.filesDir, "history/hypotheses.jsonl"))
            Hypotheses.book = book
            val recorder = LearningRecorder(File(context.applicationContext.filesDir, "history/ideas_seen.txt"), TradeHistory::event, book = book)
            val firstRun = !TradeHistory.hasEvents
            AgentActivityBus.sink = { event ->
                TradeHistory.record("[FLOOR] ${event.title} ${event.symbol}: ${event.text}", event.atMs)
                val type = when (event.kind) {
                    FloorEventKind.CYCLE_START, FloorEventKind.PHASE -> EventType.STUDY
                    FloorEventKind.DECISION -> when (event.decision) {
                        CycleDecision.TRADE -> EventType.APPROVED
                        CycleDecision.BLOCKED -> EventType.VETOED
                        else -> EventType.ACTIVITY
                    }
                    FloorEventKind.POSITION_OPENED -> EventType.ENTRY
                    FloorEventKind.POSITION_CLOSED -> EventType.ACTIVITY
                    FloorEventKind.SKIPPED -> EventType.ACTIVITY
                    FloorEventKind.OPERATION -> when {
                        event.decision == CycleDecision.BLOCKED || listOf("VETO", "BLOCK", "REJECT").any { event.text.contains(it, ignoreCase = true) } -> EventType.VETOED
                        event.decision == CycleDecision.TRADE || listOf("APPROVED", "CONSENSUS", "ACCEPTED").any { event.text.contains(it, ignoreCase = true) } -> EventType.APPROVED
                        else -> EventType.ACTIVITY
                    }
                }
                TradeHistory.event(JournalEvent(event.atMs, type, event.symbol, "${event.title}: ${event.text}", listOfNotNull(event.side?.let { "side: $it" }, event.pnlUsd?.let { "PnL: $it USDT" })))
            }
            hub.attachStore(AgentStore(File(context.applicationContext.filesDir, "agent_memory.json")))
            // Keep ledger entries saved by earlier versions, then record every new discard as it happens.
            if (firstRun) ledger.entries().forEach { recorder.discarded(it, it.fingerprint) }
            // Once: seed the reporting ledger with verdicts saved before it existed, at their original times.
            if (book.records().isEmpty()) ledger.entries().sortedBy { it.atMs }.forEach(recorder::evaluated)
            ledger.onVerdict = recorder::evaluated
            ledger.permanentRejections = true
        ledger.listener = { entry, spec -> recorder.discarded(entry, RuleText.describe(spec)) }
        com.scalper.bot.trading.FilterDiagnostics.source = { com.scalper.bot.history.IdeaCounts.of(book.records()).discardedFindings }
            hub.observer = recorder
            LossQueue.init(File(context.applicationContext.filesDir, "history/loss_queue.tsv"))
            TradeContexts.init(File(context.applicationContext.filesDir, "history/trade_contexts.tsv"))
            hub.attachJournal(JournalArchive(File(context.applicationContext.filesDir, "history/trade_journal.jsonl")))
            // Once: hand the Critic every losing trade already on record, Live.
            val backfilled = File(context.applicationContext.filesDir, "history/loss_backfill.done")
            if (!backfilled.exists()) {
                hub.fullJournal().filter { it.pnlUsd < 0.0 }.forEach {
                    LossQueue.add(PendingLoss(it.symbol, ExchangePolicy.LABEL, it.strategyId?.removePrefix(PureStrategy.ID_PREFIX)))
                }
                try { backfilled.parentFile?.mkdirs(); backfilled.writeText("1") } catch (_: Exception) { /* retried next launch */ }
            }
        }
        // Backend health monitoring, order ledger, safety gate and the reconcile loop. Idempotent.
        ExecutionRouter.start(context)
        // Owns the autonomous trading loop so it survives tab switches, backgrounding and screen lock. Idempotent; it also
        // restores (and resumes) a running trading session after the process was killed, which is why this runs last and
        // is also reached from AutoTradeService when Android restarts the app with no Activity.
        AutoTradeController.init(context)
        // Intel refresh is independent of bot state and trade decisions; starts even when auto-trading is OFF.
        IntelligenceRefreshWorker.start(context)
        // Live results (including positions closed outside the app) and the report after each trading session.
        LiveCloseRecorder.start(context)
        // The council must be ready before the report centre, which convenes it after each session.
        com.scalper.bot.council.CouncilStore.init(context)
        // Live ledger: imports Bitget fills and bills by exchange id, derives realised profit and equity, reconciles with Bitget.
        LiveAccounting.start(context)
        SessionReportCenter.start(context)
        // Trading desk: regime detection, forward strategy research for the day-trading and scalping agents, research and lifecycle.
        DeskRuntime.start(context)
    }
}
