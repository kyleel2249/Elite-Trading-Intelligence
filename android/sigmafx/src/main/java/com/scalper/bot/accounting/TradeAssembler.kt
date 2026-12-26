package com.scalper.bot.accounting

import kotlin.math.abs
import kotlin.math.min

/**
 * One closed trade assembled from ledger fills. [id] is derived from the exchange's first trade id of the position, so it
 * is the same on every run and is what keeps the journal to one report per trade.
 */
data class LedgerTrade(
    val id: String,
    val symbol: String,
    val side: String,
    val openedAtMs: Long,
    val closedAtMs: Long,
    val entryAvg: Double,
    val exitAvg: Double,
    val size: Double,
    val grossPnl: Double,
    /** Fees of every fill of the position, opening and closing, as a positive cost. */
    val fees: Double,
    /** Funding settled while the position was open (signed). */
    val funding: Double,
    /** True when the opening fills precede the ledger, so the entry is derived from price and P&L. */
    val entryDerived: Boolean,
    val fillKeys: List<String>,
    /** False if one or more fills lacked exchange fee detail; net is provisional until the fee is reconciled. */
    val feesKnown: Boolean = true
) {
    val net: Double get() = grossPnl - fees + funding
}

/**
 * Everything the fills and funding say, split into closed trades and what is not yet part of one. The identity
 * `trades.net + openGross - openFees + unallocatedFunding == sum of fill and funding wallet deltas` always holds, so no
 * amount is lost or counted twice when trades are built.
 */
data class Assembly(
    val trades: List<LedgerTrade>,
    val openGross: Double,
    val openFees: Double,
    val unallocatedFunding: Double,
    val orphanTrades: Int,
    val pendingOrphans: Int
) {
    val tradesNet: Double get() = trades.sumOf { it.net }
    val openNet: Double get() = openGross - openFees
}

object TradeAssembler {
    /** A close with no known opening is held back this long so the rest of its order can arrive. */
    const val SETTLE_MS = 60_000L

    private class NFill(
        val key: String, val orderId: String, val symbol: String, val side: String, val closes: Boolean,
        val price: Double, val size: Double, val profit: Double, val fee: Double, val feeKnown: Boolean, val atMs: Long
    )

    private class Group(val symbol: String, val side: String, val orphan: Boolean, val orderId: String) {
        val keys = ArrayList<String>()
        var openQty = 0.0; var openNotional = 0.0; var closeQty = 0.0; var closeNotional = 0.0
        var gross = 0.0; var fees = 0.0; var feesKnown = true
        var qty = 0.0; var peak = 0.0
        var firstAt = Long.MAX_VALUE; var lastAt = 0L
    }

    private fun idOf(key: String) = key.removePrefix("fill:")

    private fun order(rows: List<LedgerRow>): List<LedgerRow> = rows.sortedWith(
        compareBy<LedgerRow> { it.atMs }.thenBy { idOf(it.key).substringBefore('#').toLongOrNull() ?: Long.MAX_VALUE }.thenBy { it.key }
    )

    /** Turns raw rows into hedge-style fills, netting one-way fills against the running position of their symbol. */
    private fun normalise(fills: List<LedgerRow>): List<NFill> {
        val out = ArrayList<NFill>()
        val net = HashMap<String, Double>()
        for (r in fills) {
            val side = r.side
            val closes = r.closes
            if (side != null && closes != null) {
                out += NFill(r.key, r.orderId, r.symbol, side, closes, r.price, r.size, r.realized, r.fee, r.feeKnown, r.atMs)
                continue
            }
            val q = net[r.symbol] ?: 0.0
            val signed = if (r.direction == "SELL") -r.size else r.size
            val eps = 1e-9 + 1e-9 * abs(q)
            if (abs(q) <= eps || (q > 0) == (signed > 0)) {
                out += NFill(r.key, r.orderId, r.symbol, if (signed > 0) "LONG" else "SHORT", false, r.price, r.size, r.realized, r.fee, r.feeKnown, r.atMs)
                net[r.symbol] = q + signed
            } else {
                val closeSize = min(r.size, abs(q))
                val share = closeSize / r.size
                out += NFill(r.key, r.orderId, r.symbol, if (q > 0) "LONG" else "SHORT", true, r.price, closeSize, r.realized, r.fee * share, r.feeKnown, r.atMs)
                val remainder = r.size - closeSize
                var after = q + (if (signed > 0) closeSize else -closeSize)
                if (remainder > eps) {
                    out += NFill(r.key + "#r", r.orderId, r.symbol, if (signed > 0) "LONG" else "SHORT", false, r.price, remainder, 0.0, r.fee * (1.0 - share), r.feeKnown, r.atMs)
                    after += if (signed > 0) remainder else -remainder
                }
                net[r.symbol] = after
            }
        }
        return out
    }

    private fun add(g: Group, f: NFill) {
        g.keys += f.key
        g.fees += f.fee
        g.feesKnown = g.feesKnown && f.feeKnown
        g.gross += f.profit
        g.firstAt = min(g.firstAt, f.atMs)
        g.lastAt = maxOf(g.lastAt, f.atMs)
        if (f.closes) {
            g.closeQty += f.size; g.closeNotional += f.price * f.size; g.qty -= f.size
        } else {
            g.openQty += f.size; g.openNotional += f.price * f.size; g.qty += f.size
            g.peak = maxOf(g.peak, g.qty)
        }
    }

    private fun emit(g: Group): LedgerTrade? {
        if (g.closeQty <= 0.0) return null
        val exit = g.closeNotional / g.closeQty
        val derived = g.orphan || g.openQty <= 0.0
        val entry = if (!derived) g.openNotional / g.openQty
        else if (g.side == "LONG") exit - g.gross / g.closeQty else exit + g.gross / g.closeQty
        return LedgerTrade(
            id = "bitget:${g.symbol}:${g.side}:${idOf(g.keys.first())}", symbol = g.symbol, side = g.side,
            openedAtMs = g.firstAt, closedAtMs = g.lastAt, entryAvg = entry, exitAvg = exit, size = g.closeQty,
            grossPnl = g.gross, fees = g.fees, funding = 0.0, entryDerived = derived, fillKeys = g.keys.toList(), feesKnown = g.feesKnown
        )
    }

    fun assemble(rows: List<LedgerRow>, nowMs: Long): Assembly {
        val fills = order(rows.filter { it.kind == RowKind.FILL })
        val trades = ArrayList<LedgerTrade>()
        val active = HashMap<String, Group>()
        var orphans = 0

        fun finish(g: Group) { emit(g)?.let { trades += it; if (g.orphan) orphans++ } }

        for (f in normalise(fills)) {
            val bk = "${f.symbol}|${f.side}"
            var g = active[bk]
            if (!f.closes) {
                if (g != null && g.orphan) { finish(g); active.remove(bk); g = null }
                if (g == null) { g = Group(f.symbol, f.side, false, ""); active[bk] = g }
                add(g, f)
            } else {
                if (g != null && g.orphan && g.orderId != f.orderId) { finish(g); active.remove(bk); g = null }
                if (g == null) { g = Group(f.symbol, f.side, true, f.orderId); active[bk] = g }
                add(g, f)
                if (!g.orphan) {
                    val eps = 1e-9 + 1e-9 * g.peak
                    // A close larger than the known opening means the opening predates the ledger; the position is done either way.
                    if (g.qty <= eps) { finish(g); active.remove(bk) }
                }
            }
        }

        var openGross = 0.0
        var openFees = 0.0
        var pending = 0
        for (g in active.values) {
            if (g.orphan && nowMs - g.lastAt >= SETTLE_MS) { finish(g); continue }
            if (g.orphan) pending++
            openGross += g.gross
            openFees += g.fees
        }

        // Funding goes to the trade(s) of the same symbol that were open when it settled, by entry notional.
        val funding = HashMap<String, Double>()
        var unallocated = 0.0
        for (r in rows) {
            if (r.kind != RowKind.FUNDING) continue
            val open = trades.filter { it.symbol == r.symbol && r.atMs in it.openedAtMs..it.closedAtMs }
            if (open.isEmpty()) { unallocated += r.cash; continue }
            val weights = open.map { abs(it.entryAvg * it.size) }
            val total = weights.sum()
            open.forEachIndexed { i, t ->
                val share = if (total > 0.0) weights[i] / total else 1.0 / open.size
                funding.merge(t.id, r.cash * share, Double::plus)
            }
        }
        val done = trades.map { it.copy(funding = funding[it.id] ?: 0.0) }.sortedWith(compareBy<LedgerTrade> { it.closedAtMs }.thenBy { it.id })
        return Assembly(done, openGross, openFees, unallocated, orphans, pending)
    }
}
