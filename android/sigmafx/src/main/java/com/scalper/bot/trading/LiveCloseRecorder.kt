package com.scalper.bot.trading

import android.content.Context
import android.util.Log
import com.scalper.bot.AppGraph
import com.scalper.bot.agents.LossQueue
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.agents.PendingLoss
import com.scalper.bot.agents.RuleText
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.history.EventType
import com.scalper.bot.history.DecisionAudit
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditRecord
import com.scalper.bot.history.AuditStage
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.history.TradeHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** One closed Bitget position as reported by the exchange. [netProfit] is after fees and funding. */
data class ClosedPosition(
    val symbol: String,
    val side: String,
    val openAvg: Double,
    val closeAvg: Double,
    val pnl: Double,
    val netProfit: Double,
    val openedAt: Long,
    val closedAt: Long
) {
    /** The exchange's net profit when it supplied one, otherwise its gross PnL. NaN when neither is usable. */
    val realized: Double get() = if (netProfit.isFinite()) netProfit else pnl
}

/** Pure parsing and matching of Bitget closed-position history (testable without a network). */
object ClosedPositions {
    private fun num(o: JSONObject, key: String): Double = o.optString(key).toDoubleOrNull()?.takeIf { it.isFinite() } ?: Double.NaN
    private fun time(o: JSONObject, key: String): Long = o.optString(key).toDoubleOrNull()?.toLong() ?: 0L

    /** Bitget v2 /api/v2/mix/position/history-position, called directly with the device's own keys. */
    fun parseBitget(body: String): List<ClosedPosition>? {
        val root = try { JSONObject(body) } catch (_: Exception) { return null }
        if (root.optString("code") != "00000") return null
        val list = root.optJSONObject("data")?.optJSONArray("list") ?: return null
        val out = ArrayList<ClosedPosition>()
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val side = when (p.optString("holdSide")) { "long" -> "LONG"; "short" -> "SHORT"; else -> continue }
            val symbol = p.optString("symbol").takeIf { it.isNotEmpty() } ?: continue
            out += ClosedPosition(symbol, side, num(p, "openAvgPrice"), num(p, "closeAvgPrice"), num(p, "pnl"), num(p, "netProfit"), time(p, "ctime"), time(p, "utime"))
        }
        return out
    }

    /** The backend's /api/positions/history payload, which uses the same fields already normalised. */
    fun parseBackend(body: String): List<ClosedPosition>? {
        val root = try { JSONObject(body) } catch (_: Exception) { return null }
        if (!root.optBoolean("ok", false)) return null
        val arr = root.optJSONArray("closed") ?: return null
        val out = ArrayList<ClosedPosition>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val side = p.optString("side").takeIf { it == "LONG" || it == "SHORT" } ?: continue
            val symbol = p.optString("symbol").takeIf { it.isNotEmpty() } ?: continue
            out += ClosedPosition(symbol, side, num(p, "openAvgPrice"), num(p, "closeAvgPrice"), num(p, "pnl"), num(p, "netProfit"), time(p, "openedAt"), time(p, "closedAt"))
        }
        return out
    }

    fun usable(p: ClosedPosition): Boolean = p.openAvg.isFinite() && p.openAvg > 0.0 && p.closeAvg.isFinite() && p.closeAvg > 0.0 && p.realized.isFinite()

    /** Whether an already recorded Live trade is this exchange position. */
    fun sameTrade(p: ClosedPosition, symbol: String, side: String, entry: Double, exit: Double): Boolean =
        p.symbol == symbol && p.side == side && kotlin.math.abs(p.openAvg - entry) <= entry * 1e-9 && kotlin.math.abs(p.closeAvg - exit) <= exit * 1e-9

    /** The earliest closed position of the same symbol and side that opened after the order was created. */
    fun match(entry: LedgerEntry, list: List<ClosedPosition>): ClosedPosition? =
        list.filter {
            it.symbol == entry.symbol && it.side == entry.side &&
                it.openedAt >= entry.createdAt - 120_000L && it.closedAt >= entry.createdAt &&
                it.openAvg.isFinite() && it.openAvg > 0.0 && it.closeAvg.isFinite() && it.closeAvg > 0.0 && it.realized.isFinite()
        }.minByOrNull { it.closedAt }

    /** Price move in the trade's favour as a percentage (negative for a loss). */
    fun movePct(side: String, open: Double, close: Double): Double {
        if (open <= 0.0) return 0.0
        val raw = (close / open - 1.0) * 100.0
        return if (side == "SHORT") -raw else raw
    }
}

/**
 * Feeds Live results back into the agents. The execution router closes a ledger entry when the exchange no longer
 * reports the position, but it does not know the realised PnL. This reads it from Bitget's closed-position history
 * (never estimated), then writes the trade report and journal event, credits the strategy, and, for a loss, queues it
 * for the Critic so the strategy's rules are rewritten. Trades opened or closed outside the app are imported from Bitget's
 * fill history by [com.scalper.bot.accounting.LiveAccounting], which also puts the exact net P&L on every report.
 */
object LiveCloseRecorder {
    private const val INTERVAL_MS = 30_000L
    private const val GIVE_UP_MS = 24L * 3600 * 1000
    private const val PER_PASS = 5

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val done = HashSet<String>()
    @Volatile private var started = false
    @Volatile private var doneFile: File? = null
    @Volatile private var appContext: Context? = null

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        appContext = context.applicationContext
        DeptRecords.init(context)
        DepartmentStore.init(context)
        val f = File(context.applicationContext.filesDir, "history/live_closed_done.txt")
        doneFile = f
        try { if (f.isFile) synchronized(done) { done.addAll(f.readLines()) } } catch (_: Exception) { /* start with none processed */ }
        scope.launch {
            while (isActive) {
                try { processOnce() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("LiveCloseRecorder", "pass failed", e) }
                delay(INTERVAL_MS)
            }
        }
    }

    /** Periodic visibility for confirmed Live positions; estimates never drive execution or replace exchange P/L. */
    private suspend fun monitorOpenLivePositions() {
        val context = appContext ?: return
        // ExecutionRouter reconciles through either the backend or signed device route and exposes the
        // exchange-reported base size, entry price, stop and liquidation price by durable client order id.
        val exchangePositions = ExecutionRouter.livePositions.value
        val ledgerEntries = OrderLedger.openLive().filter { ExchangePolicy.allowed(it.exchange) }
        val marked = ArrayList<Triple<LedgerEntry, ExchangePosition, OpenPnl>>()
        for (entry in ledgerEntries.take(20)) {
            val actual = exchangePositions[entry.clientOrderId] ?: continue
            val entryPrice = actual.entryPrice.takeIf { it.isFinite() && it > 0.0 } ?: continue
            val mark = try { MarketRepository.lastPrice(entry.symbol, ExchangePolicy.LABEL) }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) { null }
            ?.takeIf { it.isFinite() && it > 0.0 } ?: continue
            // Use Bitget-reported base size and average entry; do not infer either from intended capital/notional.
            OpenPositionPnl.live(actual.side, actual.size, entryPrice, mark)?.let {
                TradePositionNotifier.liveMarked(context, entry, it, actual)
                marked += Triple(entry, actual, it)
            }
            if (EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY && !actual.isProtected) {
                TradePositionNotifier.liveProtectionMissing(context, entry, actual)
            }
        }
        // Surface exchange positions that have no corresponding confirmed app ledger entry (manual or orphaned positions).
        for ((clientOrderId, actual) in exchangePositions) {
            if (ledgerEntries.none { it.clientOrderId == clientOrderId }) {
                TradePositionNotifier.liveUntrackedPosition(context, actual)
            }
        }
        TradePositionNotifier.livePortfolioMarked(context, marked, exchangePositions.size)
    }
    private fun isDone(id: String) = synchronized(done) { id in done }

    private fun markDone(id: String) {
        synchronized(done) { done += id }
        try {
            val f = doneFile ?: return
            f.parentFile?.mkdirs()
            f.appendText(id + "\n")
        } catch (_: Exception) { /* worst case the entry is re-checked after a restart and matched again */ }
    }

    suspend fun processOnce() {
        monitorOpenLivePositions()
        val now = System.currentTimeMillis()
        val pending = OrderLedger.all().filter {
            it.mode == TradingModeStore.LIVE && it.state == OrderState.CLOSED && ExchangePolicy.allowed(it.exchange) && !isDone(it.clientOrderId)
        }.take(PER_PASS)
        for (e in pending) {
            val list = try { fetch(e) } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            val match = list?.let { ClosedPositions.match(e, it) }
            if (match == null) {
                if (now - e.updatedAt > GIVE_UP_MS) {
                    TradeHistory.event(JournalEvent(now, EventType.REPORT, e.symbol, "LIVE ${e.side} closed on the exchange; realised PnL could not be retrieved",
                        listOf("The exchange history did not return a matching closed position within 24 hours, so no PnL was recorded or estimated.",
                            "strategy used: ${e.strategyId ?: "not recorded"}")))
                    markDone(e.clientOrderId)
                }
                continue
            }
            record(e, match)
            markDone(e.clientOrderId)
        }
    }

    /**
     * True while the app's own Live order for this symbol and side has not been recorded yet: still open, or closed on the
     * exchange and waiting for this recorder. That report carries the strategy, so the Live ledger leaves it to this class
     * and only amends its P&L afterwards. Orders created long after the trade closed are ignored.
     */
    fun awaitingRecord(symbol: String, side: String, closedAtMs: Long): Boolean = OrderLedger.all().any {
        it.mode == TradingModeStore.LIVE && it.symbol == symbol && it.side == side && it.createdAt - 120_000L <= closedAtMs &&
            (it.active || (it.state == OrderState.CLOSED && !isDone(it.clientOrderId)))
    }

    private suspend fun fetch(e: LedgerEntry): List<ClosedPosition>? {
        val ex = e.exchange.lowercase(Locale.US)
        val start = e.createdAt - 120_000L
        if (e.route.startsWith("direct")) {
            val c = withContext(Dispatchers.IO) { AppGraph.secureStore?.credentials(ex) } ?: return null
            if (c.extra.isBlank()) return null
            val path = "/api/v2/mix/position/history-position?productType=USDT-FUTURES&symbol=${e.symbol}&startTime=$start&limit=20"
            val r = BitgetGateway(DefaultDirectHttp, c).send("GET", path)
            return if (r.code == 200) ClosedPositions.parseBitget(r.body) else null
        }
        if (!BackendConfig.isConfigured) return null
        val token = AuthRepository.idToken() ?: return null
        val r = ApiClient.get("/api/positions/history?exchange=$ex&symbol=${e.symbol}&startTime=$start", token)
        return if (r.code == 200) ClosedPositions.parseBackend(r.body) else null
    }

    private suspend fun record(e: LedgerEntry, m: ClosedPosition) {
        val now = System.currentTimeMillis()
        val pct = ClosedPositions.movePct(e.side, m.openAvg, m.closeAvg)
        val net = m.realized
        runCatching {
            DecisionAudit.record(AuditRecord(
                atMs = m.closedAt.takeIf { it > 0L } ?: now, mode = TradingModeStore.LIVE, symbol = e.symbol,
                agent = "Order Flow Sniper Outcome", stage = AuditStage.EXIT, outcome = AuditOutcome.EXECUTED,
                reason = "Bitget closed-position history matched this client order; realised net PnL reconciled.",
                conditions = listOf(
                    AuditCondition("trade_result", null, OrderFlowSniper.realizedOutcome(m.netProfit)),
                    AuditCondition("realised_net_pnl_usdt", null, if (m.netProfit.isFinite()) String.format(Locale.US, "%.8f", m.netProfit) else "UNAVAILABLE"),
                    AuditCondition("gross_pnl_usdt", null, String.format(Locale.US, "%.8f", m.pnl)),
                    AuditCondition("net_price_move_pct", null, String.format(Locale.US, "%.6f", ClosedPositions.movePct(e.side, m.openAvg, m.closeAvg)))
                ),
                flowId = OrderFlowSniper.auditFlowId(e.clientOrderId)
            ))
        }
        val reason = "EXCHANGE CLOSE (take-profit, trailing profit stop, manual or liquidation)"
        runCatching { AgentActivityBus.operation(e.symbol, "ORDER FLOW SNIPER OUTCOME",
            if (m.netProfit.isFinite()) "${OrderFlowSniper.realizedOutcome(m.netProfit)} - Bitget net PnL ${String.format(Locale.US, "%.4f", m.netProfit)} USDT"
            else "Bitget net PnL unavailable; gross PnL ${String.format(Locale.US, "%.4f", m.pnl)} USDT recorded separately", e.side) }
        DeptTradeCodec.parseStrategyId(e.strategyId)?.let { (dept, tags) ->
            if (e.notionalUsd > 0.0) DeptRecords.add(DeptTrade(m.closedAt.takeIf { it > 0L } ?: now, dept, e.symbol, true,
                net / e.notionalUsd * 100.0, tags, DeptBacktester.sessionLabel(e.createdAt)))
        }
        val rules = e.strategyId?.let { id -> AppGraph.strategyBook.get(id)?.spec?.let { RuleText.describe(it) } }
        withContext(Dispatchers.Main.immediate) {
            AppGraph.hub.onTradeClosed(e.symbol, ExchangePolicy.LABEL, e.side, m.openAvg, m.closeAvg, pct, net, reason, null, e.strategyId, "LIVE",
                m.closedAt.takeIf { it > 0L } ?: now, m.openedAt)
            // Today's Live realised figure is set from the Bitget ledger (LiveAccounting); adding it here as well would count it twice.
            if (net < 0.0) LossQueue.add(PendingLoss(e.symbol, ExchangePolicy.LABEL, e.strategyId))
        }
        val f = { d: Double, dp: Int -> String.format(Locale.US, "%.${dp}f", d) }
        val summary = "LIVE ${e.side} closed ${e.symbol}: net ${f(net, 4)} USDT (${f(pct, 3)}% price move)"
        appContext?.let { TradePositionNotifier.liveClosed(it, e, m, net, pct) }
        TradeHistory.record("[LIVE CLOSED] ${e.symbol} ${e.side} net ${f(net, 4)} USDT, entry ${m.openAvg}, exit ${m.closeAvg}", now)
        TradeHistory.event(
            JournalEvent(
                now, EventType.REPORT, e.symbol, summary,
                listOfNotNull(
                    "entry ${m.openAvg}, exit ${m.closeAvg}; exchange gross PnL ${f(m.pnl, 4)} USDT, net after fees and funding ${f(net, 4)} USDT",
                    "strategy used: ${e.strategyId ?: "not recorded for this order"}",
                    rules?.let { "strategy rules: $it" },
                    "route: ${e.route}; order ${e.exchangeOrderId ?: e.clientOrderId}",
                    if (net < 0.0) "Critic: this loss was queued; the Critic will rewrite this strategy's rules and every attempt is journaled." else null
                )
            )
        )
    }
}
