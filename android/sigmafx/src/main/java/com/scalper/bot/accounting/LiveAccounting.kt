package com.scalper.bot.accounting

import android.content.Context
import android.util.Log
import com.scalper.bot.AppGraph
import com.scalper.bot.agents.LossQueue
import com.scalper.bot.agents.PendingLoss
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import com.scalper.bot.history.EventType
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.trading.BitgetGateway
import com.scalper.bot.trading.ClosedPositions
import com.scalper.bot.trading.DefaultDirectHttp
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.LiveCloseRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Everything the LIVE dashboard, journal and reconciliation screens show, as of [lastSyncAtMs]. */
data class LiveAccountSnapshot(
    val equity: EquitySnapshot?,
    val reconciliation: Reconciliation?,
    val allTime: PortfolioTotals?,
    val today: PortfolioTotals?,
    val closedTrades: Int,
    val closedTradesNet: Double,
    /** Fees, partial-close P&L and funding that belong to positions not yet closed. Part of realised profit, not yet of a trade. */
    val openPositionNet: Double,
    val coverageStartMs: Long,
    val lastSyncAtMs: Long,
    val syncing: Boolean,
    /** Empty when the last sync was clean, otherwise why it was not. */
    val problem: String,
    /** Per-position closed-trade breakdown assembled from unique Bitget fills and funding rows. */
    val closedTradeDetails: List<LedgerTrade> = emptyList()
) {
    companion object { val EMPTY = LiveAccountSnapshot(null, null, null, null, 0, 0.0, 0.0, 0L, 0L, false, "", emptyList()) }
}

/**
 * Owns the LIVE books. It imports Bitget's fills and account bills into a permanent ledger keyed by exchange ids, derives
 * realised profit, closed trades and equity from that ledger, reconciles them with Bitget's own account figures, and keeps
 * the trade journal and the Live risk figure consistent with it. Every figure is recomputed from the set of unique ledger
 * rows, so no trade can be applied twice.
 */
object LiveAccounting {
    private const val INTERVAL_MS = 60_000L
    private const val RETRY_MS = 30_000L
    private const val FIRST_DELAY_MS = 8_000L
    private const val BILL_MARGIN_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    @Volatile private var started = false
    @Volatile private var snapshot = LiveAccountSnapshot.EMPTY
    @Volatile private var ledger: LedgerStore? = null
    @Volatile private var stateStore: ImportStateStore? = null
    @Volatile private var mapFile: File? = null
    private val tradeToReport = HashMap<String, String>()
    private var lastAccount: AccountFigures? = null
    private var lastPositions: List<OpenPositionFigure>? = null
    private var lastLogged = ""

    /** Do not let unverified positive PnL increase today's risk budget; preserve verified losses. */
    internal fun realisedForRisk(netRealized: Double, feeIncomplete: Boolean): Double =
        if (feeIncomplete && netRealized > 0.0) 0.0 else netRealized

    fun snapshot(): LiveAccountSnapshot = snapshot

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        val dir = File(context.applicationContext.filesDir, "history")
        ledger = LedgerStore(File(dir, "live_ledger.jsonl"))
        stateStore = ImportStateStore(File(dir, "live_ledger_state.json"))
        val map = File(dir, "live_ledger_journal.tsv")
        mapFile = map
        try {
            if (map.isFile) map.readLines().forEach { line ->
                val parts = line.split('\t')
                if (parts.size == 2) tradeToReport[parts[0]] = parts[1]
            }
        } catch (_: Exception) { /* trades are re-matched against the journal on the next pass */ }
        scope.launch {
            delay(FIRST_DELAY_MS)
            while (isActive) {
                val ok = try { sync() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("LiveAccounting", "sync failed", e); false }
                delay(if (ok) INTERVAL_MS else RETRY_MS)
            }
        }
    }

    /** Runs a sync now (for the Sync button). Returns after it has finished. */
    suspend fun syncNow(): Boolean = sync()

    /**
     * Measures the wallet balance from Bitget's current figure again. Use after a deposit, withdrawal or transfer the ledger
     * cannot see; it is never done automatically because that would hide a real difference.
     */
    suspend fun reanchor() {
        val store = stateStore ?: return
        mutex.withLock { store.save(store.load().copy(anchorAtMs = null, anchorWalletUsd = null)) }
        sync()
    }

    private fun backendUnwrap(r: com.scalper.bot.data.HttpResult): HistoryResponse {
        val root = try { JSONObject(r.body) } catch (_: Exception) { return HistoryResponse(r.code, r.body) }
        val payload = root.optJSONObject("payload")
        return if (r.code == 200 && root.optBoolean("ok", false) && payload != null) HistoryResponse(200, payload.toString())
        else HistoryResponse(502, JSONObject().put("code", "backend").put("msg", root.optString("error", root.optString("message", "HTTP ${r.code}"))).toString())
    }

    /** Device-signed direct calls when Bitget keys (with passphrase) are saved, otherwise the signed-in backend. */
    private suspend fun transport(): HistoryHttp? {
        val creds = withContext(Dispatchers.IO) { AppGraph.secureStore?.credentials(ExchangePolicy.ONLY_EXCHANGE) }
        if (creds != null && creds.extra.isNotBlank()) {
            return HistoryHttp { kind, query ->
                val path = "${kind.bitgetPath}?$query"
                val r = BitgetGateway(DefaultDirectHttp, creds).send("GET", path)
                HistoryResponse(r.code, r.body)
            }
        }
        if (!BackendConfig.isConfigured) return null
        val token = AuthRepository.idToken() ?: return null
        return HistoryHttp { kind, query ->
            val name = when (kind) { HistoryKind.FILLS -> "fills"; HistoryKind.BILLS -> "bills"; HistoryKind.ACCOUNT -> "account"; HistoryKind.POSITIONS -> "positions" }
            backendUnwrap(ApiClient.get("/api/history/$name?$query", token))
        }
    }

    private suspend fun sync(): Boolean = mutex.withLock { runSync() }

    private suspend fun runSync(): Boolean {
        val store = ledger ?: return false
        val states = stateStore ?: return false
        snapshot = snapshot.copy(syncing = true)
        try {
            val http = transport()
            if (http == null) {
                snapshot = snapshot.copy(problem = "Live ledger needs Bitget API keys (Connect API) or a signed-in backend.")
                return false
            }
            val now = System.currentTimeMillis()
            val result = BitgetHistoryImporter(http, store).sync(states.load(), now)
            states.save(result.state)
            result.account?.let { lastAccount = it }
            result.positions?.let { lastPositions = it }
            val rows = withContext(Dispatchers.IO) { store.all() }
            val assembly = TradeAssembler.assemble(rows, now)
            withContext(Dispatchers.Default) { syncJournal(assembly.trades, result.state.coverageStartMs) }

            val today = PortfolioAccounting.totals(rows, PortfolioAccounting.startOfDay(now))
            val feeIncomplete = assembly.trades.any { !it.feesKnown }
            AppGraph.liveRiskGuard.syncRealizedToday(realisedForRisk(today.netRealized, feeIncomplete))

            val synced = minOf(result.state.fillsSyncedToMs, result.state.billsSyncedToMs)
            val recon = EquityEngine.reconcile(
                ReconInput(result.account, result.positions, rows, result.state.anchor, result.state.coverageStartMs, synced - BILL_MARGIN_MS, result.state.skippedRows, result.state.conflicts), now
            )
            val feeIncompleteCount = assembly.trades.count { !it.feesKnown }
            val problem = result.errors.firstOrNull()?.let { "Bitget history: $it" }
                ?: if (recon.status != CheckStatus.OK) "Bitget accounting reconciliation: ${recon.status}"
                else if (feeIncompleteCount > 0) "Fee reconciliation incomplete for $feeIncompleteCount closed trade(s); net PnL remains provisional until exchange fee details arrive."
                else ""
            snapshot = LiveAccountSnapshot(
                equity = EquityEngine.snapshot(lastAccount, lastPositions, rows, result.state.anchor, now),
                reconciliation = recon, allTime = PortfolioAccounting.totals(rows), today = today,
                closedTrades = assembly.trades.size, closedTradesNet = assembly.tradesNet, openPositionNet = assembly.openNet + assembly.unallocatedFunding,
                coverageStartMs = result.state.coverageStartMs, lastSyncAtMs = now, syncing = false, problem = problem,
                closedTradeDetails = assembly.trades
            )
            logIfChanged(result, recon)
            return result.errors.isEmpty()
        } finally {
            snapshot = snapshot.copy(syncing = false)
        }
    }

    private fun logIfChanged(r: SyncResult, recon: Reconciliation) {
        val line = "LIVE ledger +${r.added.inserted} new, ${r.added.duplicates} already stored; reconciliation ${recon.status}"
        if (r.added.inserted == 0 && lastLogged.endsWith(recon.status.name)) return
        lastLogged = line
        TradeHistory.record("[LIVE LEDGER] $line" + (r.errors.firstOrNull()?.let { " ($it)" } ?: ""), System.currentTimeMillis())
    }

    private fun remember(tradeId: String, reportId: String) {
        tradeToReport[tradeId] = reportId
        try { mapFile?.let { it.parentFile?.mkdirs(); it.appendText("$tradeId\t$reportId\n") } } catch (_: Exception) { /* matched again next pass */ }
    }

    /**
     * Gives every closed Live trade exactly one journal report whose P&L is the ledger's net. A trade the app placed already
     * has a report (written with its strategy by [LiveCloseRecorder]); it is matched, never duplicated, and its P&L is set
     * to the exact figure. A trade opened or closed on Bitget directly gets a report of its own. A report for a trade the
     * app is still about to record is left for the recorder.
     */
    private suspend fun syncJournal(trades: List<LedgerTrade>, coverageStartMs: Long) {
        val f = { d: Double, dp: Int -> String.format(Locale.US, "%.${dp}f", d) }
        val live = withContext(Dispatchers.Main.immediate) { AppGraph.hub.fullJournal() }.filter { it.executionMode == "LIVE" }
        val claimed = HashSet<String>(tradeToReport.values)
        for (t in trades) {
            if (t.closedAtMs < coverageStartMs) continue
            // Never overwrite a journal's realised PnL with a provisional gross figure when Bitget omitted fee detail.
            // The next sync reassembles the same stable trade id and retries once the missing fee rows arrive.
            if (!t.feesKnown) continue
            var reportId = tradeToReport[t.id]
            if (reportId == null) {
                val match = live.firstOrNull { it.id !in claimed && JournalMatch.matches(it.symbol, it.side, it.atMs, it.entryPrice, it.exitPrice, t) }
                if (match != null) { reportId = match.id; claimed += match.id; remember(t.id, match.id) }
            }
            if (reportId == null) {
                if (LiveCloseRecorder.awaitingRecord(t.symbol, t.side, t.closedAtMs)) continue
                val pct = ClosedPositions.movePct(t.side, t.entryAvg, t.exitAvg)
                withContext(Dispatchers.Main.immediate) {
                    AppGraph.hub.onTradeClosed(t.symbol, ExchangePolicy.LABEL, t.side, t.entryAvg, t.exitAvg, pct, t.net,
                        "EXCHANGE CLOSE (imported from Bitget fills)", null, null, "LIVE", t.closedAtMs, t.openedAtMs, t.id,
                        grossPnlUsd = t.grossPnl, feesUsd = t.fees, fundingUsd = t.funding)
                    if (t.net < 0.0) LossQueue.add(PendingLoss(t.symbol, ExchangePolicy.LABEL, null))
                }
                TradeHistory.event(JournalEvent(t.closedAtMs, EventType.REPORT, t.symbol,
                    "LIVE ${t.side} imported from Bitget fills: net ${f(t.net, 4)} USDT",
                    listOf("entry ${t.entryAvg}${if (t.entryDerived) " (derived: the opening fills predate the ledger)" else ""}, exit ${t.exitAvg}, size ${t.size}",
                        "gross ${f(t.grossPnl, 4)}, fees ${f(t.fees, 4)}, funding ${f(t.funding, 4)} USDT",
                        "strategy used: none recorded (not matched to an order tracked by the app)")))
                remember(t.id, t.id)
                continue
            }
            val id = reportId
            val note = "P&L set to the Bitget ledger: net ${f(t.net, 4)} USDT (gross ${f(t.grossPnl, 4)}, fees ${f(t.fees, 4)}, funding ${f(t.funding, 4)})."
            withContext(Dispatchers.Main.immediate) { AppGraph.hub.amendReportPnl(id, t.net, note, grossPnlUsd = t.grossPnl, feesUsd = t.fees, fundingUsd = t.funding) }
        }
    }
}
