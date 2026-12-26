package com.scalper.bot.agents

import org.json.JSONObject
import java.io.File

/**
 * Permanent append-only trade journal (one JSON object per line). The in-app list is only a recent window of it.
 * A later line with the same id is an amendment of that report (the Live ledger uses it to put Bitget's exact net
 * P&L on a report), so readers always see one report per id, with the newest content.
 */
class JournalArchive(private val file: File) {
    private var ids: HashSet<String>? = null

    /** Folder the permanent history files live in; the Critic record sits beside the journal. */
    val directory: File? get() = file.parentFile

    private fun known(): HashSet<String> = ids ?: HashSet(all().map { it.id }).also { ids = it }

    private fun isTorn() = file.length() > 0L && !file.readText().endsWith("\n")

    /** Appends reports not already stored. */
    @Synchronized
    fun add(reports: List<TradeReport>) {
        val seen = known()
        val fresh = reports.filter { it.id !in seen }.distinctBy { it.id }
        if (fresh.isEmpty()) return
        file.parentFile?.mkdirs()
        // A leading newline isolates a line left half written by a process kill.
        file.appendText((if (isTorn()) "\n" else "") + fresh.joinToString("") { TradeReportJson.toJson(it).toString() + "\n" })
        fresh.forEach { seen += it.id }
    }

    /** Stores a new version of a report. It keeps its place in the journal and replaces the earlier content on read. */
    @Synchronized
    fun amend(report: TradeReport) {
        val seen = known()
        file.parentFile?.mkdirs()
        file.appendText((if (isTorn()) "\n" else "") + TradeReportJson.toJson(report).toString() + "\n")
        seen += report.id
    }

    /** Every stored report, oldest append first, one per id. Unreadable lines are skipped, never deleted. */
    @Synchronized
    fun all(): List<TradeReport> {
        if (!file.isFile) return emptyList()
        val byId = LinkedHashMap<String, TradeReport>()
        file.readLines().forEach { line ->
            val r = try { TradeReportJson.fromJson(JSONObject(line)) } catch (e: Exception) { null }
            if (r != null) byId[r.id] = r
        }
        return byId.values.toList()
    }
}
