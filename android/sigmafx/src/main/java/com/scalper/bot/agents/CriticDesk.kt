package com.scalper.bot.agents

import java.util.Locale

/** The Critic's view of the actual trade history: every closed trade, Live. */
object CriticDesk {
    data class Brief(val lines: List<String>, val losingEntryTimes: List<Long>, val session: String? = null)

    private fun f(d: Double, dp: Int) = String.format(Locale.US, "%.${dp}f", d)

    /** Trades on the same pair or the same strategy. Totals cover all of them; the newest [shown] are listed. */
    fun brief(all: List<TradeReport>, symbol: String, strategyId: String?, shown: Int = 25, session: String? = null): Brief {
        val scoped = all.distinctBy { it.id }.filter { session == null || it.entrySession.equals(session, ignoreCase = true) }
        val related = scoped.filter { it.symbol == symbol || (strategyId != null && it.strategyId?.contains(strategyId) == true) }.sortedByDescending { it.atMs }
        val lines = ArrayList<String>()
        lines += "trade history available to the Critic: ${all.size} trades (${all.count { it.executionMode == "LIVE" }} Live); related: ${related.size}"
        related.groupBy { it.entrySession }.toSortedMap().forEach { (entrySession, sessionTrades) ->
            lines += "$entrySession entries: ${sessionTrades.size} trades, ${sessionTrades.count { it.pnlUsd > 0.0 }} wins, net ${f(sessionTrades.sumOf { it.pnlUsd }, 4)} USDT"
            sessionTrades.groupBy { it.exitSession }.toSortedMap().forEach { (exitSession, exits) ->
                lines += "  exits in $exitSession: ${exits.size} trades (counted once under entry session)"
            }
            sessionTrades.groupBy { it.executionMode }.toSortedMap().forEach { (mode, list) ->
                lines += "  $mode: ${list.size} trades, net ${f(list.sumOf { it.pnlUsd }, 4)} USDT"
            }
        }
        related.take(shown).forEach {
            lines += "${it.executionMode} ${it.symbol} ${it.side} entry ${it.entryPrice} exit ${it.exitPrice} net ${f(it.pnlUsd, 4)} USDT ${it.exitReason}; strategy ${it.strategyId ?: "none"}"
        }
        return Brief(lines, related.filter { it.symbol == symbol && it.pnlUsd < 0.0 && it.openedAtMs > 0L }.map { it.openedAtMs }, session)
    }
}
