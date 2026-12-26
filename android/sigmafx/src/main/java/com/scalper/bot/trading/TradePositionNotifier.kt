package com.scalper.bot.trading

import android.content.Context
import com.scalper.bot.desk.DeskNotifier
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Human-readable trade lifecycle notifications. Values come from the local position model or confirmed exchange
 * ledger/history; a submitted order is never described as a filled position.
 */
object TradePositionNotifier {
    private data class MarkDelivery(val atMs: Long, val netUsd: Double)
    private val markDeliveries = HashMap<String, MarkDelivery>()
    private val deliveryLock = Any()
    private const val MARK_INTERVAL_MS = 60_000L
    private const val MIN_PNL_CHANGE_USD = 0.05

    /** Throttle mark-to-market notifications by time and material P/L movement. */
    private fun shouldDeliverMark(key: String, netUsd: Double, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(deliveryLock) {
            val previous = markDeliveries[key]
            val changed = previous == null || abs(netUsd - previous.netUsd) >= max(MIN_PNL_CHANGE_USD, abs(previous.netUsd) * 0.10)
            val due = previous == null || now - previous.atMs >= MARK_INTERVAL_MS
            if (!changed && !due) false else { markDeliveries[key] = MarkDelivery(now, netUsd); true }
        }

    /** Live P/L is explicitly labelled estimated; exchange close history remains authoritative. */
    fun liveMarked(context: Context, e: LedgerEntry, pnl: OpenPnl, actual: ExchangePosition? = null) {
        if (!shouldDeliverMark("live:${e.clientOrderId}", pnl.netUsd)) return
        val text = listOf(
            "Status: OPEN on Bitget • mark-to-market estimate",
            "Position: ${e.symbol} • ${e.side} • ${e.botName}",
            "Entry: ${fmt(e.entryPrice ?: Double.NaN)} • Mark: ${fmt(pnl.markPrice)}",
            "Estimated unrealised gross P/L: ${fmt(pnl.grossUsd)} USDT",
            "Estimated round-trip costs: ${fmt(pnl.costsUsd)} USDT",
            "Estimated net P/L: ${fmt(pnl.netUsd)} USDT",
            "Exchange-reported size: ${actual?.let { fmt(it.size, 6) } ?: "unavailable"} base units • notional ${actual?.let { fmt(it.notionalUsd, 2) } ?: "unavailable"} USDT",
            "Capital / margin: ${fmt(e.capitalUsd, 2)} USDT • ${e.leverage}x",
            "Protection: ${if (actual?.isProtected == true) "exchange stop verified" else "not verified by position snapshot"}",
            "Exchange order: ${e.exchangeOrderId ?: e.clientOrderId}",
            "Note: exchange-reported close history remains authoritative."
        ).joinToString("\n")
        DeskNotifier.send(context, id(e.clientOrderId, "live-mark"), "LIVE POSITION UPDATE • ${e.symbol} ${e.side}", text)
    }

    fun liveProtectionMissing(context: Context, e: LedgerEntry, p: ExchangePosition) {
        val key = "protection:${e.clientOrderId}"
        if (!shouldDeliverMark(key, 0.0)) return
        DeskNotifier.sendCritical(context, id(e.clientOrderId, "protection-missing"), "LIVE PROTECTION WARNING • ${p.symbol}",
            "Bitget currently reports no stop-loss on this open ${p.side} position. Verify protection in the exchange immediately.\nSize: ${fmt(p.size, 6)} • Entry: ${fmt(p.entryPrice)}\nThe app will not claim protection is active until Bitget reports it.")
    }

    fun liveUntrackedPosition(context: Context, p: ExchangePosition) {
        val key = "untracked:${p.symbol}:${p.side}"
        if (!shouldDeliverMark(key, 0.0)) return
        DeskNotifier.sendCritical(context, id(key, "untracked"), "UNTRACKED LIVE POSITION • ${p.symbol}",
            "Bitget reports an open ${p.side} position that has no matching confirmed JP SIGMA order-ledger entry.\nSize: ${fmt(p.size, 6)} • Entry: ${fmt(p.entryPrice)} • Notional: ${fmt(p.notionalUsd, 2)} USDT\nCheck whether this was opened manually or whether the local order ledger needs reconciliation. No automatic close was sent.")
    }

    fun livePortfolioMarked(context: Context, rows: List<Triple<LedgerEntry, ExchangePosition, OpenPnl>>, exchangeOpenCount: Int) {
        val net = rows.sumOf { it.third.netUsd }
        val gross = rows.sumOf { it.third.grossUsd }
        val notional = rows.sumOf { it.second.notionalUsd }
        val unprotected = rows.count { !it.second.isProtected }
        val key = "live-portfolio:$exchangeOpenCount"
        if (!shouldDeliverMark(key, net)) return
        val text = listOf(
            "Mode: LIVE • exchange-reconciled positions",
            "Bitget open positions: $exchangeOpenCount • app-tracked: ${rows.size}",
            "Tracked notional: ${fmt(notional, 2)} USDT",
            "Estimated unrealised gross P/L: ${fmt(gross)} USDT",
            "Estimated unrealised net P/L: ${fmt(net)} USDT",
            "Positions without exchange-reported stop: $unprotected",
            "Tracked: ${rows.take(8).joinToString { "${it.first.symbol} ${it.first.side}" }.ifBlank { "none" }}"
        ).joinToString("\n")
        DeskNotifier.send(context, id(key, "portfolio"), "LIVE PORTFOLIO UPDATE", text)
    }

    fun liveProgress(context: Context, e: LedgerEntry, stage: String) {
        val text = listOf(
            "Status: $stage",
            "Position request: ${e.symbol} • ${e.side} • ${e.botName}",
            "Capital: ${fmt(e.capitalUsd, 2)} USDT • Notional: ${fmt(e.notionalUsd, 2)} USDT",
            "Exchange order: ${e.exchangeOrderId ?: e.clientOrderId}",
            "Details: ${e.note.ifBlank { "Awaiting exchange reconciliation." }}"
        ).joinToString("\n")
        DeskNotifier.send(context, id(e.clientOrderId, "live-progress-$stage"), "LIVE ORDER • ${e.symbol}", text)
    }

    fun riskAlert(context: Context, key: String, title: String, detail: String) {
        DeskNotifier.sendCritical(context, id(key, "risk"), title, detail)
    }
    private fun fmt(value: Double, digits: Int = 4): String =
        if (value.isFinite()) String.format(Locale.US, "%,.${digits}f", value) else "—"

    private fun id(key: String, event: String): Int =
        (key.hashCode() * 31 + event.hashCode()).let { if (it == Int.MIN_VALUE) 1 else abs(it).coerceAtLeast(1) }

    fun liveOpened(context: Context, e: LedgerEntry) {
        val title = "LIVE POSITION OPEN • ${e.symbol} ${e.side}"
        val text = listOf(
            "Status: CONFIRMED OPEN on exchange",
            "Position: ${e.symbol} • ${e.side} • ${e.botName}",
            "Capital / margin: ${fmt(e.capitalUsd, 2)} USDT",
            "Position amount: ${fmt(e.notionalUsd, 2)} USDT notional • ${e.leverage}x",
            "Entry price: ${e.entryPrice?.let { fmt(it) } ?: "exchange confirmed; price pending"}",
            "Unrealised P/L: awaiting live mark-price reconciliation",
            "Protection: ${if (e.protectionVerified) "verified" else "verification pending"}",
            "Order: ${e.exchangeOrderId ?: e.clientOrderId}"
        ).joinToString("\n")
        DeskNotifier.send(context, id(e.clientOrderId, "live-open"), title, text)
    }

    fun liveAwaitingClosePnl(context: Context, e: LedgerEntry) {
        val text = listOf(
            "Status: CLOSED on exchange",
            "Position: ${e.symbol} • ${e.side}",
            "Capital / margin: ${fmt(e.capitalUsd, 2)} USDT",
            "Position amount: ${fmt(e.notionalUsd, 2)} USDT notional • ${e.leverage}x",
            "Realised P/L: retrieving confirmed exchange history; no estimate shown.",
            "Order: ${e.exchangeOrderId ?: e.clientOrderId}"
        ).joinToString("\n")
        DeskNotifier.send(context, id(e.clientOrderId, "live-close-pending"), "LIVE POSITION CLOSED • ${e.symbol}", text)
    }

    fun liveRejected(context: Context, e: LedgerEntry) {
        val text = listOf(
            "Status: REJECTED • no confirmed position opened",
            "Requested: ${e.symbol} • ${e.side}",
            "Capital: ${fmt(e.capitalUsd, 2)} USDT • Notional: ${fmt(e.notionalUsd, 2)} USDT",
            "Reason: ${e.note.ifBlank { "Exchange rejected or order was not accepted." }}"
        ).joinToString("\n")
        DeskNotifier.sendCritical(context, id(e.clientOrderId, "live-rejected"), "LIVE ORDER REJECTED • ${e.symbol}", text)
    }

    fun liveClosed(context: Context, e: LedgerEntry, closed: ClosedPosition, net: Double, movePct: Double) {
        val text = listOf(
            "Status: CLOSED • confirmed from exchange history",
            "Position: ${e.symbol} • ${e.side}",
            "Capital / margin: ${fmt(e.capitalUsd, 2)} USDT",
            "Position amount: ${fmt(e.notionalUsd, 2)} USDT notional • ${e.leverage}x",
            "Entry: ${fmt(closed.openAvg)} • Exit: ${fmt(closed.closeAvg)}",
            "Realised net P/L: ${fmt(net)} USDT",
            "Price move: ${fmt(movePct, 3)}%",
            "Exchange gross P/L: ${fmt(closed.pnl)} USDT"
        ).joinToString("\n")
        DeskNotifier.send(context, id(e.clientOrderId, "live-close-final"), "LIVE POSITION RESULT • ${e.symbol}", text)
    }
}
