package com.scalper.bot.history

import com.scalper.bot.trading.Evidence
import com.scalper.bot.trading.FilterDiagnostics
import com.scalper.bot.trading.Finding
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class IdeaVerdict { GENERATED, APPROVED, OBSERVATION, INSUFFICIENT, FAILED }

/** One step in the life of an idea. An idea is one rule set ([fingerprint]) on one pair. */
data class IdeaRecord(
    val atMs: Long,
    val symbol: String,
    val fingerprint: String,
    val verdict: IdeaVerdict,
    val findings: List<Finding> = emptyList()
) {
    val idea: String get() = "$symbol|$fingerprint"
}

/**
 * Counts for one reporting scope. Every evaluated idea sits in exactly one outcome (its latest verdict in the
 * scope), so approved + observation + insufficient + failed always equals evaluated.
 */
data class IdeaCounts(
    val generated: Int,
    val awaiting: Int,
    val approved: Int,
    val observation: Int,
    val insufficient: Int,
    val failed: Int,
    val discardedFindings: List<List<Finding>>
) {
    val evaluated: Int get() = approved + observation + insufficient + failed
    val discarded: Int get() = insufficient + failed

    fun lines(scope: String): List<String> = listOf(
        "$scope",
        "  Ideas generated (first seen in this scope): $generated",
        "  Generated in this scope, not yet evaluated: $awaiting",
        "  Ideas evaluated: $evaluated",
        "    Approved: $approved",
        "    Still under observation: $observation",
        "    Rejected, insufficient evidence: $insufficient",
        "    Rejected, demonstrated failure: $failed",
        "  Discarded ideas (insufficient + failed): $discarded"
    )

    /** Which filters stopped the discarded ideas counted above, from the very same records. */
    fun filterLines(): List<String> {
        val detailed = discardedFindings.filter { it.isNotEmpty() }
        if (detailed.isEmpty()) return emptyList()
        return listOf("${detailed.size} of $discarded discarded idea(s) carry filter detail (one idea can hit several filters).") +
            FilterDiagnostics.stats(detailed).map { "${it.filter}: stopped ${it.blocked}, alone ${it.onlyBlocker}, near misses ${it.nearMisses}" }
    }

    companion object {
        /** [all] is the whole history in the order written; [within] selects the reporting scope. */
        fun of(all: List<IdeaRecord>, within: (Long) -> Boolean = { true }): IdeaCounts {
            val firstSeen = HashMap<String, Long>()
            all.forEach { r -> firstSeen.merge(r.idea, r.atMs) { a, b -> minOf(a, b) } }
            val latest = HashMap<String, IdeaRecord>()
            all.forEach { r ->
                if (r.verdict != IdeaVerdict.GENERATED && within(r.atMs)) {
                    val old = latest[r.idea]
                    if (old == null || r.atMs >= old.atMs) latest[r.idea] = r
                }
            }
            val generated = firstSeen.filterValues(within).keys
            fun count(v: IdeaVerdict) = latest.values.count { it.verdict == v }
            return IdeaCounts(
                generated.size, generated.count { it !in latest },
                count(IdeaVerdict.APPROVED), count(IdeaVerdict.OBSERVATION),
                count(IdeaVerdict.INSUFFICIENT), count(IdeaVerdict.FAILED),
                latest.values.filter { it.verdict == IdeaVerdict.INSUFFICIENT || it.verdict == IdeaVerdict.FAILED }.map { it.findings }
            )
        }
    }
}

/**
 * The single authoritative hypothesis ledger for reporting: append-only, one JSON object per line.
 * Reports and screens take idea counts from here and nowhere else.
 */
class HypothesisBook(private val file: File) {
    private val items: MutableList<IdeaRecord> by lazy {
        if (!file.isFile) ArrayList() else file.useLines { lines -> lines.mapNotNull(::parse).toMutableList() }
    }
    private val last by lazy { HashMap<String, IdeaRecord>().also { m -> items.forEach { m[it.idea] = it } } }

    @Synchronized fun records(): List<IdeaRecord> = items.toList()

    @Synchronized
    fun add(r: IdeaRecord) {
        val previous = last[r.idea]
        if (previous != null) {
            if (r.verdict == IdeaVerdict.GENERATED) return
            // The same verdict repeated within the hour is the same evaluation.
            if (previous.verdict == r.verdict && r.atMs - previous.atMs < REPEAT_MS) return
        }
        file.parentFile?.mkdirs()
        file.appendText(JSONObject().put("at", r.atMs).put("sym", r.symbol).put("fp", r.fingerprint)
            .put("v", r.verdict.name).put("f", Evidence.encode(r.findings)).toString() + "\n")
        items.add(r)
        last[r.idea] = r
    }

    private fun parse(line: String): IdeaRecord? = try {
        val o = JSONObject(line)
        IdeaRecord(o.getLong("at"), o.getString("sym"), o.getString("fp"), IdeaVerdict.valueOf(o.getString("v")), Evidence.decode(o.optJSONArray("f")))
    } catch (e: Exception) {
        null
    }

    companion object {
        const val REPEAT_MS = 60 * 60_000L
    }
}

/** App-wide access to the authoritative ledger, used by every report and screen. */
object Hypotheses {
    @Volatile var book: HypothesisBook? = null

    fun records(): List<IdeaRecord> = book?.records() ?: emptyList()

    private val day = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx", Locale.US)

    /** The counts for one scope followed by the all-time counts, each labelled, so they are never confused. */
    fun report(all: List<IdeaRecord>, zone: ZoneId, scope: String?, within: (Long) -> Boolean = { true }): List<String> {
        val total = IdeaCounts.of(all)
        val since = all.minOfOrNull { it.atMs }?.let { day.format(Instant.ofEpochMilli(it).atZone(zone)) }
        val out = ArrayList<String>()
        var shown = total
        if (scope != null) {
            shown = IdeaCounts.of(all, within)
            out += shown.lines(scope)
        }
        out += total.lines("ALL TIME" + (since?.let { " (records since $it)" } ?: ""))
        val filters = shown.filterLines()
        if (filters.isNotEmpty()) {
            out += "WHICH FILTERS STOPPED IDEAS (" + (scope ?: "ALL TIME") + "; nothing is loosened automatically)"
            out += filters
        }
        return out
    }
}
