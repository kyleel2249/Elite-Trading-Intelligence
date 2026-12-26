package com.scalper.bot.accounting

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/** Totals over a set of ledger rows. [netRealized] is the trading result: gross P&L minus fees plus funding. */
data class PortfolioTotals(
    val fills: Int,
    val closingFills: Int,
    val grossRealized: Double,
    val fees: Double,
    val funding: Double,
    val transfers: Double,
    val firstAtMs: Long?,
    val lastAtMs: Long?
) {
    val netRealized: Double get() = grossRealized - fees + funding
}

/**
 * Portfolio accounting derived from the ledger. Nothing here keeps a running counter: every figure is recomputed from the
 * set of unique ledger rows, so an imported trade is applied exactly once however often it is fetched, in whatever
 * order, and a restart can never double or lose it.
 */
object PortfolioAccounting {
    fun totals(rows: List<LedgerRow>, fromMs: Long = Long.MIN_VALUE, toMs: Long = Long.MAX_VALUE): PortfolioTotals {
        var fills = 0; var closing = 0
        var gross = 0.0; var fees = 0.0; var funding = 0.0; var transfers = 0.0
        var first: Long? = null; var last: Long? = null
        for (r in rows) {
            if (r.atMs < fromMs || r.atMs > toMs || !r.kind.countedInWallet) continue
            when (r.kind) {
                RowKind.FILL -> { fills++; if (r.closes == true || r.realized != 0.0) closing++; gross += r.realized; fees += r.fee }
                RowKind.FUNDING -> funding += r.cash
                RowKind.TRANSFER -> transfers += r.cash
                else -> continue
            }
            first = first?.let { minOf(it, r.atMs) } ?: r.atMs
            last = last?.let { maxOf(it, r.atMs) } ?: r.atMs
        }
        return PortfolioTotals(fills, closing, gross, fees, funding, transfers, first, last)
    }

    /** Wallet change from rows after [afterMs] up to and including [uptoMs]: trading, funding and transfers. */
    fun walletFlow(rows: List<LedgerRow>, afterMs: Long, uptoMs: Long): Double =
        rows.asSequence().filter { it.kind.countedInWallet && it.atMs > afterMs && it.atMs <= uptoMs }.sumOf { it.walletDelta }

    fun startOfDay(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
}

/** The point the wallet balance is measured from: Bitget's own wallet balance at [atMs]. */
data class Anchor(val atMs: Long, val walletUsd: Double)

enum class EquitySource { EXCHANGE, ESTIMATED, UNAVAILABLE }

/** The LIVE account as the dashboard shows it. [equityUsd] is Bitget's figure when it is available. */
data class EquitySnapshot(
    val atMs: Long,
    val source: EquitySource,
    val equityUsd: Double?,
    val walletUsd: Double?,
    val unrealizedUsd: Double?,
    val availableUsd: Double?,
    val marginInUseUsd: Double?
)

enum class CheckStatus { OK, WARN, MISMATCH, UNAVAILABLE }

/** One comparison of a JP SIGMA figure with the matching Bitget figure. */
data class ReconCheck(
    val name: String,
    val jp: Double?,
    val bitget: Double?,
    val tolerance: Double,
    val note: String
) {
    val diff: Double? get() = if (jp != null && bitget != null) jp - bitget else null
    val status: CheckStatus
        get() {
            val d = diff ?: return CheckStatus.UNAVAILABLE
            val a = abs(d)
            return when { a <= tolerance -> CheckStatus.OK; a <= tolerance * 5.0 -> CheckStatus.WARN; else -> CheckStatus.MISMATCH }
        }
}

data class Reconciliation(val atMs: Long, val checks: List<ReconCheck>, val notes: List<String>, val statuses: List<CheckStatus>) {
    /** The worst status among checks that could be made; UNAVAILABLE only when none could be. */
    val status: CheckStatus
        get() {
            val made = statuses.filter { it != CheckStatus.UNAVAILABLE }
            return when {
                made.isEmpty() -> CheckStatus.UNAVAILABLE
                made.any { it == CheckStatus.MISMATCH } -> CheckStatus.MISMATCH
                made.any { it == CheckStatus.WARN } -> CheckStatus.WARN
                else -> CheckStatus.OK
            }
        }
}

/** What the reconciliation is given. Windows are chosen so both sides cover exactly the same period. */
data class ReconInput(
    val account: AccountFigures?,
    val positions: List<OpenPositionFigure>?,
    val rows: List<LedgerRow>,
    val anchor: Anchor?,
    /** Period over which fills and bills are compared; the end leaves time for both streams to have caught up. */
    val billWindowFromMs: Long,
    val billWindowToMs: Long,
    val skippedRows: Int = 0,
    val conflicts: Int = 0
)

object EquityEngine {
    private fun tolerance(base: Double, ref: Double?): Double = maxOf(base, 1e-4 * abs(ref ?: 0.0))

    fun snapshot(account: AccountFigures?, positions: List<OpenPositionFigure>?, rows: List<LedgerRow>, anchor: Anchor?, nowMs: Long): EquitySnapshot {
        if (account != null) {
            val equity = if (account.equityIncludesUnrealized) account.accountEquity else account.accountEquity + account.unrealizedPl
            return EquitySnapshot(account.atMs, EquitySource.EXCHANGE, equity, account.walletBalance, account.unrealizedPl, account.available, account.locked)
        }
        if (anchor != null) {
            val wallet = anchor.walletUsd + PortfolioAccounting.walletFlow(rows, anchor.atMs, nowMs)
            val unrealized = positions?.sumOf { it.computedUnrealized }
            return EquitySnapshot(nowMs, EquitySource.ESTIMATED, wallet + (unrealized ?: 0.0), wallet, unrealized, null, null)
        }
        return EquitySnapshot(nowMs, EquitySource.UNAVAILABLE, null, null, null, null, null)
    }

    fun reconcile(input: ReconInput, nowMs: Long): Reconciliation {
        val checks = ArrayList<ReconCheck>()
        val notes = ArrayList<String>()
        val account = input.account
        val anchor = input.anchor

        val expectedWallet = if (account != null && anchor != null) anchor.walletUsd + PortfolioAccounting.walletFlow(input.rows, anchor.atMs, account.atMs) else null
        val jpUnrealized = input.positions?.sumOf { it.computedUnrealized }
        val notional = input.positions?.sumOf { it.notional } ?: 0.0

        val walletTol = tolerance(0.02, account?.walletBalance)
        val unrealTol = 0.05 + 0.005 * abs(account?.unrealizedPl ?: 0.0) + 1e-4 * notional
        checks += ReconCheck("Wallet balance", expectedWallet, account?.walletBalance, walletTol,
            if (anchor == null) "Waiting for the first Bitget balance to measure from." else "Balance at first sync plus every fill, funding and transfer since.")
        checks += ReconCheck("Unrealised P&L", jpUnrealized, account?.unrealizedPl, unrealTol, "Recomputed from entry, mark price and size of each open position.")
        checks += ReconCheck("Account equity", if (expectedWallet != null && jpUnrealized != null) expectedWallet + jpUnrealized else null,
            account?.let { if (it.equityIncludesUnrealized) it.accountEquity else it.accountEquity + it.unrealizedPl }, walletTol + unrealTol,
            "JP SIGMA wallet plus JP SIGMA unrealised P&L.")

        val inWindow = input.rows.filter { it.atMs in input.billWindowFromMs..input.billWindowToMs }
        val fills = inWindow.filter { it.kind == RowKind.FILL }
        val bills = inWindow.filter { it.kind == RowKind.BILL_TRADE }
        // With no bills in the window there is nothing to compare against; that is reported as unavailable, never as a match.
        val haveBills = bills.isNotEmpty()
        fun cmp(name: String, jp: Double, bitget: Double, base: Double, note: String) =
            ReconCheck(name, if (haveBills) jp else null, if (haveBills) bitget else null, tolerance(base, bitget), note)
        val net = cmp("Trade net (fills vs bills)", fills.sumOf { it.realized - it.fee }, bills.sumOf { it.realized - it.fee }, 0.02, "Realised P&L less fees, from fills and from Bitget's account bills.")
        val realised = cmp("Realised P&L (fills vs bills)", fills.sumOf { it.realized }, bills.sumOf { it.realized }, 0.02, "Gross realised P&L before fees.")
        val fees = cmp("Fees (fills vs bills)", fills.sumOf { it.fee }, bills.sumOf { it.fee }, 0.02, "Trading fees paid.")
        checks += net
        // The split between realised P&L and fees can differ by how a bill labels it; the net is what the wallet feels.
        val capped = net.status == CheckStatus.OK
        val statuses = ArrayList<CheckStatus>()
        for (c in checks) statuses += c.status
        for (c in listOf(realised, fees)) {
            checks += c
            statuses += if (capped && c.status == CheckStatus.MISMATCH) CheckStatus.WARN else c.status
        }

        if (input.skippedRows > 0) { notes += "${input.skippedRows} exchange rows could not be read and were skipped."; statuses += CheckStatus.WARN }
        if (input.conflicts > 0) { notes += "${input.conflicts} exchange records came back with different content than first stored; the first was kept."; statuses += CheckStatus.WARN }
        val feeUnknown = input.rows.count { it.kind == RowKind.FILL && !it.feeKnown }
        if (feeUnknown > 0) { notes += "$feeUnknown fills had no fee detail and are counted with a zero fee."; statuses += CheckStatus.WARN }
        val other = input.rows.filter { it.kind == RowKind.OTHER }
        if (other.isNotEmpty()) notes += "${other.size} bills of an unrecognised type (${other.map { it.businessType }.distinct().take(3).joinToString()}) are stored but not counted."
        return Reconciliation(nowMs, checks, notes, statuses)
    }
}

/** A result line the journal totals are built from. */
data class JournalLine(val mode: String, val pnlUsd: Double)

data class ModeTotals(val mode: String, val trades: Int, val wins: Int, val grossProfit: Double, val grossLoss: Double) {
    val net: Double get() = grossProfit - grossLoss
    val profitFactor: Double? get() = if (grossLoss > 0.0) grossProfit / grossLoss else null
}

object JournalTotals {
    fun of(lines: List<JournalLine>): List<ModeTotals> = lines.groupBy { it.mode.uppercase() }.map { (mode, l) ->
        ModeTotals(mode, l.size, l.count { it.pnlUsd > 0.0 }, l.filter { it.pnlUsd > 0.0 }.sumOf { it.pnlUsd }, -l.filter { it.pnlUsd < 0.0 }.sumOf { it.pnlUsd })
    }.sortedBy { it.mode }
}

/** Decides whether a journal report already records a ledger trade, so one trade is never reported twice. */
object JournalMatch {
    const val CLOSE_WINDOW_MS = 180_000L
    private const val REL = 2e-3

    private fun near(a: Double, b: Double) = a.isFinite() && b.isFinite() && abs(a - b) <= REL * maxOf(abs(a), abs(b))

    fun matches(symbol: String, side: String, atMs: Long, entry: Double, exit: Double, trade: LedgerTrade): Boolean =
        symbol == trade.symbol && side == trade.side && abs(atMs - trade.closedAtMs) <= CLOSE_WINDOW_MS && near(entry, trade.entryAvg) && near(exit, trade.exitAvg)
}
