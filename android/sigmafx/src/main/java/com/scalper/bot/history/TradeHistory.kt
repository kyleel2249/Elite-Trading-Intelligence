package com.scalper.bot.history

import android.content.Context
import android.util.Log
import java.io.File
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

enum class ExportKind(val label: String, val slug: String) {
    LOGS("Trade logs", "trade-logs"), JOURNAL("Trade journal", "trade-journal"),
    LEDGER("Hypothesis Ledger", "hypothesis-ledger"), DESK("Desk forward journal", "desk-journal"),
    AUDIT("Decision audit", "decision-audit")
}
enum class ExportFormat(val extension: String, val mime: String) { TXT("txt", "text/plain"), PDF("pdf", "application/pdf") }

/** A closed forward trade from the trading desk, already formatted for download. */
data class DeskLine(val atMs: Long, val text: String)

/** Records that live outside the history folder, read only when a download or listing needs them. */
class ExportData(
    val reports: () -> List<com.scalper.bot.agents.TradeReport> = { emptyList() },
    val orders: () -> List<Pair<Long, String>> = { emptyList() },
    val desk: () -> List<DeskLine> = { emptyList() }
)

/** A stored session report, ready to be merged into the combined PDF as text. */
class SessionDoc(val title: String, val lines: () -> Sequence<String>)

/** Process-wide access to the permanent history. Writes happen in order on one background thread. */
object TradeHistory {
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "trade-history").apply { isDaemon = true } }
    @Volatile private var archive: LogArchive? = null

    @Volatile private var events: EventArchive? = null

    @Synchronized
    fun init(context: Context) {
        val dir = File(context.applicationContext.filesDir, "history")
        if (archive == null) archive = LogArchive(dir)
        if (events == null) events = EventArchive(File(dir, "journal_events.jsonl"))
        DecisionAudit.init(File(dir, "audit"))
        com.scalper.bot.trading.OrderLedger.observer = com.scalper.bot.trading.Audit::ledger
    }

    val hasEvents: Boolean get() = events?.exists == true

    fun event(e: JournalEvent) {
        val a = events ?: return
        writer.execute {
            try { a.append(e) } catch (x: Exception) { Log.w("TradeHistory", "Could not save a journal event", x) }
        }
    }

    /** Journal events between two times, including everything still queued. Call off the main thread. */
    fun eventsBetween(fromMs: Long, toMs: Long): List<JournalEvent> {
        val a = events ?: return emptyList()
        return try { flush(); a.read { all -> all.filter { it.atMs in fromMs..toMs }.toList() } }
        catch (e: Exception) { Log.w("TradeHistory", "Could not read journal events", e); emptyList() }
    }

    fun record(message: String, atMs: Long = System.currentTimeMillis()) {
        val a = archive ?: return
        writer.execute {
            try { a.append(message, atMs) } catch (e: Exception) { Log.w("TradeHistory", "Could not save a log line", e) }
        }
    }

    /** Waits until every queued line is on disk. */
    private fun flush() { writer.submit {}.get() }

    fun recent(limit: Int): List<LogLine> {
        val a = archive ?: return emptyList()
        return try { flush(); a.recent(limit) } catch (e: Exception) { Log.w("TradeHistory", "Could not read history", e); emptyList() }
    }

    /** Log lines stamped inside [fromMs]..[toMs], oldest first. The sequence is lazy: consume it off the main thread. */
    fun logsBetween(fromMs: Long, toMs: Long): Sequence<LogLine> {
        val a = archive ?: return emptySequence()
        return try { flush(); a.between(fromMs, toMs) }
        catch (e: Exception) { Log.w("TradeHistory", "Could not read the log history", e); emptySequence() }
    }

    fun sizeBytes(): Long = archive?.sizeBytes() ?: 0L

    fun title(kind: ExportKind, range: ExportRange): String = "Sigmael Auto Trade ${kind.label} (${range.label})"

    fun writeDocument(out: OutputStream, format: ExportFormat, title: String, lines: Sequence<String>) {
        when (format) {
            ExportFormat.PDF -> PdfTextWriter.write(out, title, lines)
            ExportFormat.TXT -> {
                // Flushed, not closed: the stream may be one entry of a batch ZIP.
                val w = out.bufferedWriter(Charsets.UTF_8)
                w.appendLine(title)
                lines.forEach { w.appendLine(it) }
                w.flush()
            }
        }
    }

    /** Writes the whole of one kind for one period as a single document. Call off the main thread. */
    fun export(
        out: OutputStream,
        kind: ExportKind,
        format: ExportFormat,
        range: ExportRange,
        data: ExportData,
        zone: ZoneId = ZoneId.systemDefault()
    ) {
        val today = LocalDate.now(zone)
        fun within(atMs: Long) = range.contains(atMs, zone, today)
        fun emit(lines: Sequence<String>) = writeDocument(out, format, title(kind, range), lines)
        when (kind) {
            ExportKind.LOGS -> {
                val a = checkNotNull(archive) { "History is not initialised" }
                flush()
                a.read(range.fromDate(today), range.toDate(today)) { seq -> emit(seq.map { ReportFormat.log(it, zone) }) }
            }
            ExportKind.JOURNAL -> {
                val reports = data.reports().filter { within(it.atMs) }
                val orders = data.orders().filter { within(it.first) }.map { it.second }
                val a = checkNotNull(events) { "History is not initialised" }
                flush()
                a.read { all -> emit(ReportFormat.journal(reports, orders, zone) + ReportFormat.events(all.filter { within(it.atMs) }, zone)) }
            }
            ExportKind.LEDGER -> {
                val a = checkNotNull(events) { "History is not initialised" }
                flush()
                val counts = Hypotheses.report(Hypotheses.records(), zone, "PERIOD: ${range.label}", ::within)
                a.read { all -> emit(ReportFormat.ledger(all.filter { within(it.atMs) && it.type == EventType.DISCARDED }, zone, counts)) }
            }
            ExportKind.DESK -> emit(data.desk().filter { within(it.atMs) }.sortedBy { it.atMs }.asSequence().map { it.text })
            ExportKind.AUDIT -> emit(AuditReport.lines(DecisionAudit.between(0L, Long.MAX_VALUE).filter { within(it.atMs) }, zone))
        }
    }

    /**
     * Writes one PDF holding everything of a period: trade logs, trade journal, Hypothesis Ledger, desk forward journal, decision
     * audit and every session report, each section on its own page after a contents list. [sessions] is oldest first.
     * Call off the main thread.
     */
    fun exportCombinedPdf(out: OutputStream, range: ExportRange, data: ExportData, sessions: List<SessionDoc>, zone: ZoneId = ZoneId.systemDefault()) {
        val today = LocalDate.now(zone)
        fun within(atMs: Long) = range.contains(atMs, zone, today)
        val kinds = ExportKind.values().map { kind ->
            PdfSection(kind.label) { sink ->
                when (kind) {
                    ExportKind.LOGS -> {
                        val a = checkNotNull(archive) { "History is not initialised" }
                        flush()
                        a.read(range.fromDate(today), range.toDate(today)) { seq -> seq.forEach { sink.line(ReportFormat.log(it, zone)) } }
                    }
                    ExportKind.JOURNAL -> {
                        val reports = data.reports().filter { within(it.atMs) }
                        val orders = data.orders().filter { within(it.first) }.map { it.second }
                        val a = checkNotNull(events) { "History is not initialised" }
                        flush()
                        a.read { all ->
                            (ReportFormat.journal(reports, orders, zone) + ReportFormat.events(all.filter { within(it.atMs) }, zone)).forEach { sink.line(it) }
                        }
                    }
                    ExportKind.LEDGER -> {
                        val a = checkNotNull(events) { "History is not initialised" }
                        flush()
                        val counts = Hypotheses.report(Hypotheses.records(), zone, "PERIOD: ${range.label}", ::within)
                        a.read { all -> ReportFormat.ledger(all.filter { within(it.atMs) && it.type == EventType.DISCARDED }, zone, counts).forEach { sink.line(it) } }
                    }
                    ExportKind.DESK -> data.desk().filter { within(it.atMs) }.sortedBy { it.atMs }.forEach { sink.line(it.text) }
                    ExportKind.AUDIT -> AuditReport.lines(DecisionAudit.between(0L, Long.MAX_VALUE).filter { within(it.atMs) }, zone).forEach { sink.line(it) }
                }
            }
        }
        val sessionSection = PdfSection("Trade session reports") { sink ->
            sessions.forEachIndexed { i, doc ->
                if (i > 0) sink.pageBreak()
                sink.line("--- ${doc.title} ---")
                sink.line("")
                doc.lines().forEach { sink.line(it) }
            }
        }
        CombinedPdf.write(out, "Sigmael Auto Trade Complete history (${range.label})", ReportFormat.time(System.currentTimeMillis(), zone), kinds + sessionSection)
    }

    /**
     * The individual records of one kind in one period, newest first: a day of logs, a closed trade, a discarded
     * idea or a desk forward trade. Call off the main thread.
     */
    fun items(kind: ExportKind, range: ExportRange, data: ExportData, zone: ZoneId = ZoneId.systemDefault()): List<ExportItem> {
        val today = LocalDate.now(zone)
        fun within(atMs: Long) = range.contains(atMs, zone, today)
        fun stamp(atMs: Long) = BatchZip.safeName(ReportFormat.time(atMs, zone).take(19))
        val found = when (kind) {
            ExportKind.LOGS -> {
                val a = archive ?: return emptyList()
                flush()
                a.dayList(range.fromDate(today), range.toDate(today)).map { day ->
                    ExportItem("log:$day", "Logs for $day", "logs-$day", day.atStartOfDay(zone).toInstant().toEpochMilli()) {
                        a.read(day, day) { seq -> seq.map { ReportFormat.log(it, zone) }.toList() }.asSequence()
                    }
                }
            }
            ExportKind.JOURNAL -> data.reports().filter { within(it.atMs) }.map { r ->
                ExportItem("trade:${r.id}", "${ReportFormat.time(r.atMs, zone).take(16)} ${r.executionMode} ${r.symbol} ${r.side}",
                    "trade-${stamp(r.atMs)}-${BatchZip.safeName(r.symbol)}", r.atMs) { ReportFormat.journal(listOf(r), emptyList(), zone) }
            }
            ExportKind.LEDGER -> {
                val a = events ?: return emptyList()
                flush()
                a.read { all -> all.filter { it.type == EventType.DISCARDED && within(it.atMs) }.toList() }.map { e ->
                    ExportItem("idea:${e.atMs}:${e.symbol}:${e.summary.hashCode()}", "${ReportFormat.time(e.atMs, zone).take(16)} ${e.symbol} ${e.summary.take(60)}",
                        "hypothesis-${stamp(e.atMs)}-${BatchZip.safeName(e.symbol)}", e.atMs) { ReportFormat.ledger(sequenceOf(e), zone) }
                }
            }
            ExportKind.DESK -> data.desk().filter { within(it.atMs) }.map { d ->
                ExportItem("desk:${d.atMs}:${d.text.hashCode()}", d.text.take(80), "desk-${stamp(d.atMs)}", d.atMs) { sequenceOf(d.text) }
            }
            ExportKind.AUDIT -> DecisionAudit.between(0L, Long.MAX_VALUE).filter { within(it.atMs) }
                .groupBy { java.time.Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate() }.map { (day, list) ->
                    ExportItem("audit:$day", "Decision audit for $day", "decision-audit-$day", day.atStartOfDay(zone).toInstant().toEpochMilli()) { AuditReport.lines(list, zone) }
                }
        }
        return found.sortedByDescending { it.atMs }
    }
}
