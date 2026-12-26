package com.scalper.bot.agents

import com.scalper.bot.strategy.StrategyCodec
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.RejectedRegistry
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.strategy.StrategySpec
import java.util.concurrent.ConcurrentHashMap

/** PROBATION: too little data to pass, nothing measured against it. until it passes the gates. */
enum class StrategyStatus { APPROVED, PROVEN, DEMOTED, PROBATION }

class BookEntry(val spec: StrategySpec, var status: StrategyStatus, val backtestMaxDd: Double) {
    val outcomes: MutableList<Double> = ArrayList()
}

data class BookChange(val id: String, val from: StrategyStatus, val to: StrategyStatus, val reason: String)

/**
 * Memory of every strategy the agents have produced and how it has actually performed since.
 * Capital-protection rules live here: a strategy that stops working is demoted and never trades again this session.
 */
class StrategyBook(
    private val provenMinTrades: Int = 20,
    private val provenMinPf: Double = 1.2,
    private val demoteMinTrades: Int = 8,
    private val demotePf: Double = 0.9
) {
    private val entries = ConcurrentHashMap<String, BookEntry>()

    companion object {
        const val MAX_PROBATION = 12
    }

    @Synchronized
    fun register(spec: StrategySpec, backtest: BacktestResult): BookEntry =
        entries.getOrPut(spec.id) { BookEntry(spec, StrategyStatus.APPROVED, backtest.maxDrawdownPct) }.also {
            // Passing the gates and the Breaker ends a probation. Its realised trades stay on record.
            if (it.status == StrategyStatus.PROBATION) it.status = StrategyStatus.APPROVED
        }

    /** Admits an under-sampled strategy to controlled forward testing. False when the probation places are full. */
    @Synchronized
    fun registerProbation(spec: StrategySpec, backtest: BacktestResult): Boolean {
        entries[spec.id]?.let { return it.status != StrategyStatus.DEMOTED }
        if (entries.values.count { it.status == StrategyStatus.PROBATION } >= MAX_PROBATION) return false
        entries[spec.id] = BookEntry(spec, StrategyStatus.PROBATION, backtest.maxDrawdownPct)
        return true
    }

    fun get(id: String): BookEntry? = entries[id]

    fun isDemoted(id: String): Boolean = !EntryPolicy.open && isFailed(id)

    /** The stored verdict, whatever the entry policy. */
    fun isFailed(id: String): Boolean = entries[id]?.status == StrategyStatus.DEMOTED ||
        entries[id]?.let { RejectedRegistry.get(RejectedRegistry.specKey(StrategyCodec.fingerprint(it.spec))) != null } == true

    /** In live mode only PROVEN strategies may trade; otherwise any non-demoted approved strategy may. */
    fun isTradable(id: String, requireProven: Boolean): Boolean {
        val e = entries[id] ?: return false
        if (EntryPolicy.open) return true
        if (RejectedRegistry.get(RejectedRegistry.specKey(StrategyCodec.fingerprint(e.spec))) != null) return false
        return when (e.status) {
            StrategyStatus.DEMOTED -> false
            StrategyStatus.APPROVED, StrategyStatus.PROBATION -> !requireProven
            StrategyStatus.PROVEN -> true
        }
    }

    @Synchronized
    fun recordOutcome(id: String, pnlPct: Double) {
        entries[id]?.outcomes?.add(pnlPct)
    }

    /** Reviewer: promote or demote based on realised results. Returns the changes made. */
    @Synchronized
    fun review(): List<BookChange> {
        val changes = mutableListOf<BookChange>()
        for (e in entries.values) {
            if (e.status == StrategyStatus.DEMOTED) continue
            val r = BacktestResult.of(e.outcomes)
            val n = r.trades
            val ddLimit = maxOf(2 * e.backtestMaxDd, 5.0)
            if (n >= demoteMinTrades && (r.profitFactor < demotePf || r.maxDrawdownPct > ddLimit)) {
                val reason = "realised PF ${"%.2f".format(r.profitFactor)}, DD ${"%.2f".format(r.maxDrawdownPct)}% over $n trades"
                changes += BookChange(e.spec.id, e.status, StrategyStatus.DEMOTED, reason)
                e.status = StrategyStatus.DEMOTED
            } else if (e.status == StrategyStatus.APPROVED && n >= provenMinTrades && r.profitFactor >= provenMinPf && r.netPct > 0) {
                changes += BookChange(e.spec.id, e.status, StrategyStatus.PROVEN, "realised PF ${"%.2f".format(r.profitFactor)} over $n trades")
                e.status = StrategyStatus.PROVEN
            }
        }
        return changes
    }

    fun snapshot(): List<BookEntry> = entries.values.toList()

    /** Saved strategies worth re-testing on fresh data: everything not demoted. They still must pass every gate again. */
    fun reusable(): List<BookEntry> = entries.values.filter {
        EntryPolicy.open || it.status != StrategyStatus.DEMOTED && RejectedRegistry.get(RejectedRegistry.specKey(StrategyCodec.fingerprint(it.spec))) == null
    }

    @Synchronized
    fun restore(spec: StrategySpec, status: StrategyStatus, backtestMaxDd: Double, outcomes: List<Double>) {
        val e = BookEntry(spec, status, backtestMaxDd)
        e.outcomes.addAll(outcomes)
        entries[spec.id] = e
    }
}
