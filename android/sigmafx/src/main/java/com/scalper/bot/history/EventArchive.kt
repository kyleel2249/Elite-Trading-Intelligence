package com.scalper.bot.history

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class EventType { SESSION, STUDY, ENTRY, ACTIVITY, REPORT, NEW_IDEA, REWRITE, APPROVED, DISCARDED, VETOED }

data class JournalEvent(val atMs: Long, val type: EventType, val symbol: String, val summary: String, val details: List<String> = emptyList())

/** Permanent append-only record of trading and learning activity, one JSON object per line. */
class EventArchive(private val file: File) {
    @Synchronized
    fun append(e: JournalEvent) {
        file.parentFile?.mkdirs()
        val json = JSONObject().put("at", e.atMs).put("type", e.type.name).put("sym", e.symbol)
            .put("sum", e.summary).put("det", JSONArray(e.details))
        file.appendText(json.toString() + "\n")
    }

    private fun parse(line: String): JournalEvent? = try {
        val o = JSONObject(line)
        val d = o.getJSONArray("det")
        JournalEvent(o.getLong("at"), EventType.valueOf(o.getString("type")), o.getString("sym"), o.getString("sum"), (0 until d.length()).map { d.getString(it) })
    } catch (e: Exception) {
        null
    }

    /** Streams events oldest first; unreadable lines are skipped. */
    fun <T> read(block: (Sequence<JournalEvent>) -> T): T =
        if (!file.isFile) block(emptySequence()) else file.useLines { lines -> block(lines.mapNotNull(::parse)) }

    val exists: Boolean get() = file.isFile
}
