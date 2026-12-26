package com.scalper.bot.history

import com.scalper.bot.agents.TradeReport
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.TradingSession
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

data class SessionWindow(val session: TradingSession, val startMs: Long, val endMs: Long) {
    val id: String get() = "${session.name}-$endMs"
}

/** Builds the full report written after each trading session. */
object SessionReport {
    private const val HOUR = 3_600_000L

    /** Sessions whose closing time falls in ([afterMs], [upToMs]], oldest first. */
    fun ended(afterMs: Long, upToMs: Long): List<SessionWindow> {
        val out = ArrayList<SessionWindow>()
        for (s in TradingSession.values()) {
            var open = SessionSchedule.nextOpen(s, afterMs - 48 * HOUR)
            while (open <= upToMs) {
                val end = SessionSchedule.closeOf(s, open)
                if (end > afterMs && end <= upToMs) out += SessionWindow(s, open, end)
                open = SessionSchedule.nextOpen(s, open)
            }
        }
        return out.sortedBy { it.endMs }
    }

    private fun num(d: Double, dp: Int) = String.format(Locale.US, "%.${dp}f", d)

    private fun totals(label: String, list: List<TradeReport>): String {
        val wins = list.count { it.pnlUsd > 0.0 }
        val won = list.filter { it.pnlUsd > 0.0 }.sumOf { it.pnlUsd }
        val lost = -list.filter { it.pnlUsd < 0.0 }.sumOf { it.pnlUsd }
        val pf = if (lost > 0.0) num(won / lost, 2) else if (won > 0.0) "no losses" else "n/a"
        return "$label: ${list.size} trades, $wins wins (${num(if (list.isEmpty()) 0.0 else wins * 100.0 / list.size, 1)}%), net ${num(list.sumOf { it.pnlUsd }, 4)} USDT, profit factor $pf"
    }

    /** Anything worth reporting: a closed trade, or activity other than the session clock itself. */
    fun hasContent(window: SessionWindow, reports: List<TradeReport>, events: List<JournalEvent>): Boolean =
        reports.any { it.atMs in window.startMs..window.endMs } || events.any { it.type != EventType.SESSION }

    /**
     * [reports] is the whole journal; trades closed in the window are detailed, and trades closed between
     * [previousEndMs] and the window start are listed separately so none goes unreported.
     */
    fun lines(window: SessionWindow, reports: List<TradeReport>, events: List<JournalEvent>, openPositions: List<String>, previousEndMs: Long, zone: ZoneId): Sequence<String> {
        val inside = reports.filter { it.atMs in window.startMs..window.endMs }.sortedBy { it.atMs }
        val before = reports.filter { it.atMs > previousEndMs && it.atMs < window.startMs }.sortedBy { it.atMs }
        // The collector intentionally fetches a pre-session study lead and a short post-close execution grace.
        // Keep each PDF scoped to its own session so older agent events do not leak into every later report.
        val eventStart = window.startMs - SessionSchedule.STUDY_LEAD_MS
        val eventEnd = window.endMs + 2 * 60_000L
        val sessionEvents = events.filter { it.atMs in eventStart..eventEnd }
        fun trade(r: TradeReport): List<String> = listOf(
            "${ReportFormat.time(r.atMs, zone)}  ${r.executionMode}  ${r.broker} ${r.symbol} ${r.side}",
            "    opened: ${if (r.openedAtMs > 0L) ReportFormat.time(r.openedAtMs, zone) else "not recorded"}",
            "    entry ${r.entryPrice}  exit ${r.exitPrice}  PnL ${num(r.pnlUsd, 4)} USDT (${num(r.pnlPct, 3)}%)  ${r.exitReason}",
            "    strategy: ${r.strategyId ?: "none"}  data: ${r.dataMode}",
            "    probability estimate: ${r.probabilityPct?.let { "${num(it, 1)}% historical out-of-sample win rate from ${r.probabilitySampleTrades} trades" } ?: "not available (no out-of-sample sample)"}",
            "    responsible bots/agents: ${r.responsibleAgents.ifEmpty { listOf("not attributed") }.joinToString(", ")}",
            "    strategies/tactics: ${r.tactics.ifEmpty { listOf(r.strategyId ?: "not recorded") }.joinToString("; ")}"
        ) + r.analysis.map { "    analysis: $it" } + r.recommendations.map { "    recommendation: $it" } + r.panel.map { "    panel: $it" } + r.notes.map { "    note: $it" } + ""
        return sequence {
            yield("${window.session.label.uppercase(Locale.US)} SESSION REPORT")
            yield("Window: ${ReportFormat.time(window.startMs, zone)} to ${ReportFormat.time(window.endMs, zone)}")
            yield(if (window.session == TradingSession.ASIA) "Session hours: New York close (17:00 New York) to London open (08:00 London)"
                else "Session timezone: ${window.session.zone.id} (${window.session.openHour}:00-${window.session.closeHour}:00 local)")
            yield("Report timestamps below use device timezone: ${zone.id}")
            yield("")
            yield("SUMMARY")
            if (inside.isEmpty()) yield("No trades closed in this session.")
            inside.groupBy { it.executionMode }.toSortedMap().forEach { (mode, list) -> yield(totals(mode, list)) }
            listOf<Pair<String, (TradeReport) -> String>>("BY STRATEGY" to { it.strategyId ?: "none" }, "BY PAIR" to { it.symbol }).forEach { (title, by) ->
                if (inside.isNotEmpty()) {
                    yield("")
                    yield(title)
                    inside.groupBy { "${it.executionMode} ${by(it)}" }.toSortedMap().forEach { (k, list) -> yield(totals(k, list)) }
                }
            }
            yield("")
            yield("TRADES (${inside.size})")
            inside.forEach { yieldAll(trade(it)) }
            if (before.isNotEmpty()) {
                yield("CLOSED SINCE THE PREVIOUS REPORT, BEFORE THIS SESSION (${before.size})")
                before.forEach { yieldAll(trade(it)) }
            }
            yield("POSITIONS STILL OPEN WHEN THIS REPORT WAS WRITTEN (${openPositions.size})")
            openPositions.forEach { yield("    $it") }
            listOf(
                "CRITIC REWRITES" to setOf(EventType.REWRITE),
                "IDEA DISCARD EVENTS" to setOf(EventType.DISCARDED),
                "REJECTED TRADES AND VETOES" to setOf(EventType.VETOED),
                "NEW AND APPROVED IDEAS" to setOf(EventType.NEW_IDEA, EventType.APPROVED),
                "ACTIVITY (sessions, study, entries, reports)" to setOf(EventType.SESSION, EventType.STUDY, EventType.ENTRY, EventType.ACTIVITY, EventType.REPORT)
            ).forEach { (title, types) ->
                val matching = sessionEvents.filter { it.type in types }
                yield("")
                yield("$title (${matching.size})")
                matching.forEach { e ->
                    yield("${ReportFormat.time(e.atMs, zone)}  ${e.symbol}  ${e.summary}")
                    e.details.forEach { yield("    $it") }
                }
            }
            yield("")
            yield("Rewritten rules are judged on backtests of recent candles. Past results do not guarantee profit.")
        }
    }
}
