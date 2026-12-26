package com.scalper.bot.desk

import java.util.Locale

/** Pure helpers that turn desk state into what the screen and the daily notification show. */
object DeskReport {
    const val DAY_MS = 86_400_000L

    /** Cumulative net percent after each verified trade of [agentId] (oldest first), keeping the last [max] points. */
    fun curve(outcomes: List<Outcome>, agentId: String, max: Int = 120): List<Double> {
        var sum = 0.0
        val all = outcomes.filter { it.agentId == agentId && it.source.verified }.sortedBy { it.atMs }.map { sum += it.pct; sum }
        return all.takeLast(max)
    }

    fun curves(outcomes: List<Outcome>, agents: List<DeskAgent>): Map<String, List<Double>> =
        agents.associate { it.id to curve(outcomes, it.id) }

    /** Plain-text summary of the last 24 hours: trades, standings and every lifecycle change. */
    fun daily(nowMs: Long, board: List<RankedAgent>, departments: List<DepartmentPerformance>, events: List<DeskEvent>, outcomes: List<Outcome>): String {
        val since = nowMs - DAY_MS
        val recent = outcomes.filter { it.source.verified && it.atMs >= since }
        val wins = recent.count { it.pct > 0 }
        val lines = ArrayList<String>()
        lines += if (recent.isEmpty()) "No verified forward trades closed in the last 24 hours."
        else String.format(Locale.US, "%d forward trades closed: %d wins, net %+.2f%%.", recent.size, wins, recent.sumOf { it.pct })
        departments.forEach {
            lines += if (it.verifiedTrades == 0) "${it.department.label}: no verified trades yet (${it.active} active)"
            else String.format(Locale.US, "%s: %d trades, net %+.2f%%, %d active, %d suspended", it.department.label, it.verifiedTrades, it.netPct, it.active, it.suspended)
        }
        board.firstOrNull { it.rank != null }?.let {
            lines += String.format(Locale.US, "Top agent: %s (t %.2f over %d trades)", it.agent.id, it.performance.tStat, it.performance.trades)
        }
        val changes = events.filter { it.atMs >= since && it.kind in setOf("PROMOTED", "REQUALIFIED", "ACTIVATED", "SUSPENDED", "DEMOTED") }
        if (changes.isNotEmpty()) lines += "Changes: " + changes.joinToString("; ") { "${it.agentId} ${it.kind.lowercase()}" }
        return lines.joinToString("\n")
    }
}
