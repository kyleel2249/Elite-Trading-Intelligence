package com.scalper.bot.history

import com.scalper.bot.agents.TradeReport
import com.scalper.bot.trading.SessionSchedule
import java.time.ZoneId
import java.util.Locale

/** One Live order-ledger record, already formatted for the session package. */
data class OrderLine(val atMs: Long, val mode: String, val text: String)

/** Everything a finished session produced. Each source is independent so a partial read does not abort the PDF. */
class BundleSources(
    val journal: List<TradeReport>,
    val events: List<JournalEvent>,
    val orders: List<OrderLine>,
    val desk: List<DeskLine>,
    val departments: List<DeskLine>,
    val openPositions: List<String>,
    val logs: () -> Sequence<LogLine>,
    val council: List<String> = emptyList(),
    val audit: List<AuditRecord> = emptyList(),
    val lab: List<String> = emptyList(),
    val hypotheses: List<IdeaRecord> = emptyList()
)

/** Complete Live-only session package. Research-only desk analytics are clearly separated from exchange orders. */
object SessionBundle {
    const val GRACE_MS = 2 * 60_000L
    private const val RULE = "=============================================================================="

    val PARTS: List<String> = listOf(
        "Session report: results, trades, strategies, Critic rewrites, discarded and new ideas, activity",
        "Live account: results, exchange orders and open positions",
        "Trade journal and Live order records",
        "Hypothesis ledger: idea counts and discard detail",
        "Desk research journal (hypothetical analysis only)",
        "Department trade records",
        "Activity and learning timeline",
        "Complete trade log",
        "Trade council minutes",
        "Decision audit: evaluations, refusals, failed conditions, technical failures and order lifecycles",
        "Strategy Lab: historical analysis and research results"
    )

    private fun num(d: Double, dp: Int) = String.format(Locale.US, "%.${dp}f", d)

    private fun summary(label: String, list: List<TradeReport>): String {
        if (list.isEmpty()) return "$label: no closed Live trades in this session"
        val wins = list.count { it.pnlUsd > 0.0 }
        val won = list.filter { it.pnlUsd > 0.0 }.sumOf { it.pnlUsd }
        val lost = -list.filter { it.pnlUsd < 0.0 }.sumOf { it.pnlUsd }
        val pf = if (lost > 0.0) num(won / lost, 2) else if (won > 0.0) "no losses" else "n/a"
        return "$label: ${list.size} trades, $wins wins (${num(wins * 100.0 / list.size, 1)}%), net ${num(list.sumOf { it.pnlUsd }, 4)} USDT, profit factor $pf"
    }

    private fun part(n: Int, title: String, body: () -> Sequence<String>): Sequence<String> = sequence {
        yield("")
        yield(RULE)
        yield("PART $n - ${title.uppercase(Locale.US)}")
        yield(RULE)
        try {
            for (line in body()) yield(line)
        } catch (e: Exception) {
            yield("[This part could not be read completely: ${e.message ?: e.javaClass.simpleName}]")
        }
    }

    fun lines(window: SessionWindow, previousEndMs: Long, zone: ZoneId, s: BundleSources, generatedAtMs: Long = System.currentTimeMillis()): Sequence<String> {
        val from = window.startMs - SessionSchedule.STUDY_LEAD_MS
        val to = window.endMs + GRACE_MS
        val closed = s.journal.filter { it.executionMode.equals("LIVE", true) && it.atMs in window.startMs..window.endMs }.sortedBy { it.atMs }
        val orders = s.orders.filter { it.mode.equals("LIVE", true) && it.atMs in from..to }.sortedBy { it.atMs }
        val desk = s.desk.filter { it.atMs in from..to }.sortedBy { it.atMs }
        val departments = s.departments.filter { it.atMs in from..to }.sortedBy { it.atMs }
        val events = s.events.filter { it.atMs in from..to }.sortedBy { it.atMs }
        val discarded = events.filter { it.type == EventType.DISCARDED }

        val inWindow = { at: Long -> at in from..to }
        val counts = IdeaCounts.of(s.hypotheses, inWindow)
        val allTime = IdeaCounts.of(s.hypotheses)

        return sequence {
            yield("Sigmael Auto Trade - COMPLETE ${window.session.label.uppercase(Locale.US)} SESSION PACKAGE")
            yield("Live-only account report, exchange trade journal, orders, hypothesis ledger, research desk, departments, timeline and logs.")
            yield("Session window: ${ReportFormat.time(window.startMs, zone)} to ${ReportFormat.time(window.endMs, zone)}")
            yield("Records also cover the study hour before the open (from ${ReportFormat.time(from, zone)}) and the close grace (to ${ReportFormat.time(to, zone)}).")
            yield("Written: ${ReportFormat.time(generatedAtMs, zone)}    Execution mode: LIVE")
            yield("")
            yield("CONTENTS")
            PARTS.forEachIndexed { i, title -> yield("  ${i + 1}. $title") }
            yield("")
            yield("AT A GLANCE")
            yield("Closed Live trades: ${closed.size}   Live exchange order records: ${orders.size}")
            yield("Desk research records: ${desk.size}   Department records: ${departments.size}")
            yield("Journal events: ${events.size}")
            yield("Ideas this session: ${counts.evaluated} evaluated, ${counts.discarded} discarded (${counts.insufficient} insufficient evidence, ${counts.failed} failed)")
            yield("Ideas all time: ${allTime.evaluated} evaluated, ${allTime.discarded} discarded (${allTime.insufficient} insufficient evidence, ${allTime.failed} failed)")

            yieldAll(part(1, PARTS[0]) {
                SessionReport.lines(window, closed, s.events, s.openPositions, previousEndMs.coerceAtMost(window.startMs), zone)
            })

            yieldAll(part(2, PARTS[1]) {
                sequence {
                    yield("Only Live exchange orders and positions are included.")
                    yield("  " + summary("closed trades", closed))
                    yield("  exchange order records: ${orders.size}")
                    yield("  positions still open when written: ${s.openPositions.size}")
                    s.openPositions.forEach { yield("  $it") }
                    closed.groupBy { it.symbol }.toSortedMap().forEach { (symbol, list) -> yield("  " + summary(symbol, list)) }
                }
            })

            yieldAll(part(3, PARTS[2]) {
                sequence {
                    yieldAll(ReportFormat.journal(closed, emptyList(), zone))
                    yield("LIVE ORDER RECORDS (${orders.size})")
                    orders.forEach { yield(it.text) }
                }
            })

            yieldAll(part(4, PARTS[3]) { ReportFormat.ledger(discarded.asSequence(), zone, Hypotheses.report(s.hypotheses, zone, "THIS SESSION", inWindow)) })

            yieldAll(part(5, PARTS[4]) {
                sequence {
                    yield("The desk research journal is hypothetical strategy analysis on market candles. It does not create trading-account positions or submit exchange orders.")
                    yield("Research records in this session: ${desk.size}")
                    desk.forEach { yield(it.text) }
                }
            })

            yieldAll(part(6, PARTS[5]) {
                sequence {
                    yield("Closed Scalping and Day Trading department results recorded in this session: ${departments.size}")
                    departments.forEach { yield(it.text) }
                }
            })

            yieldAll(part(7, PARTS[6]) {
                sequence {
                    yield("Every journal event of the session in time order.")
                    events.forEach { e ->
                        yield("${ReportFormat.time(e.atMs, zone)}  [${e.type}] ${e.symbol}  ${e.summary}")
                        e.details.forEach { yield("    $it") }
                    }
                }
            })

            yieldAll(part(8, PARTS[7]) {
                sequence {
                    yield("Every log line of the session.")
                    var count = 0
                    for (line in s.logs()) {
                        count++
                        yield(ReportFormat.log(line, zone))
                    }
                    yield("Total log lines: $count")
                }
            })

            yieldAll(part(9, PARTS[8]) {
                if (s.council.isEmpty()) sequenceOf("No council minutes were recorded for this session.") else s.council.asSequence()
            })
            yieldAll(part(10, PARTS[9]) { AuditReport.lines(s.audit.filter { it.atMs in from..to }, zone) })
            yieldAll(part(11, PARTS[10]) {
                if (s.lab.isEmpty()) sequenceOf("No Strategy Lab results are available.") else s.lab.asSequence()
            })
            yield("")
            yield("END OF SESSION PACKAGE")
        }
    }
}
