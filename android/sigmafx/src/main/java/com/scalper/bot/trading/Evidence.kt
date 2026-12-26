package com.scalper.bot.trading

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Why one filter stopped an idea: there was not enough data to judge it, or the data showed it does not work. */
enum class FindingKind(val label: String) {
    EVIDENCE_SHORTFALL("not enough evidence"),
    PERFORMANCE_FAILURE("measured failure")
}

/** The overall verdict on an idea. A measured failure outranks any shortfall. */
enum class EvidenceClass(val headline: String) {
    PASSED("PASSED"),
    INSUFFICIENT_EVIDENCE("NOT ENOUGH EVIDENCE (not a failed strategy)"),
    FAILED("STRATEGY FAILED on measured results")
}

/**
 * One filter's finding: which filter, what was measured, what it needed and how many trades the measurement rests on.
 */
data class Finding(
    val filter: String,
    val kind: FindingKind,
    val observed: Double?,
    val required: Double?,
    val sample: Int,
    val detail: String
) {
    /** True when the measured value was within 10% of what was needed. */
    val nearMiss: Boolean
        get() {
            val o = observed ?: return false
            val r = required ?: return false
            return r != 0.0 && kotlin.math.abs(o - r) <= kotlin.math.abs(r) * NEAR_MISS_FRACTION
        }

    fun line(): String {
        fun n(v: Double?) = v?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a"
        val numbers = if (observed == null && required == null) "" else " | measured ${n(observed)}, needed ${n(required)}"
        return "$filter [${kind.label}]: $detail$numbers | based on $sample trade(s)" + if (nearMiss) " | near miss" else ""
    }

    companion object {
        const val NEAR_MISS_FRACTION = 0.10
    }
}

object Evidence {
    fun classify(findings: List<Finding>): EvidenceClass = when {
        findings.isEmpty() -> EvidenceClass.PASSED
        findings.any { it.kind == FindingKind.PERFORMANCE_FAILURE } -> EvidenceClass.FAILED
        else -> EvidenceClass.INSUFFICIENT_EVIDENCE
    }

    fun encode(findings: List<Finding>): JSONArray = JSONArray().also { a ->
        findings.forEach {
            a.put(JSONObject().put("f", it.filter).put("k", it.kind.name).put("o", it.observed ?: JSONObject.NULL)
                .put("r", it.required ?: JSONObject.NULL).put("n", it.sample).put("d", it.detail))
        }
    }

    /** Malformed entries are skipped. */
    fun decode(a: JSONArray?): List<Finding> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                Finding(o.getString("f"), FindingKind.valueOf(o.getString("k")),
                    if (o.isNull("o")) null else o.getDouble("o"), if (o.isNull("r")) null else o.getDouble("r"),
                    o.getInt("n"), o.getString("d"))
            }.getOrNull()
        }
    }
}

/** Plain-language account of a discarded idea, used by every report. */
object IdeaExplainer {
    fun explain(idea: String, market: String, stage: String, verdict: EvidenceClass, findings: List<Finding>, reason: String): List<String> {
        val out = ArrayList<String>()
        out += "${verdict.headline}: $idea on $market, stopped at ${stageLabel(stage)}."
        if (findings.isEmpty()) out += "  Recorded reason: $reason"
        else findings.forEach { out += "  - ${it.line()}" }
        out += "  What it means: " + meaning(verdict)
        out += "  What happens next: " + next(stage, verdict)
        return out
    }

    fun stageLabel(stage: String): String = when (stage) {
        "GATES" -> "the Tester's in-sample / out-of-sample gates"
        "CRITIC" -> "the Critic's rewrite test"
        "BREAKER" -> "the Breaker (sealed data at double costs)"
        "INCONCLUSIVE" -> "a test that had too little data to decide"
        "DEMOTED" -> "review of its realised trades"
        "LAB" -> "the Strategy Lab's promotion rules"
        "VALIDATION" -> "department validation"
        else -> stage
    }

    private fun meaning(v: EvidenceClass) = when (v) {
        EvidenceClass.PASSED -> "it cleared every filter."
        EvidenceClass.INSUFFICIENT_EVIDENCE -> "nothing shows the idea is bad. There are too few trades to say whether it is good or bad."
        EvidenceClass.FAILED -> "there was enough data to judge it, and the results did not meet the standard."
    }

    private fun next(stage: String, v: EvidenceClass) = when {
        v == EvidenceClass.PASSED -> "it continues to the next stage."
        v == EvidenceClass.INSUFFICIENT_EVIDENCE ->
            "it is never permanently rejected for this. It is tested again on newer candles; under the Strict policy it can " +
                "be forward tested while evidence builds, and Live stays closed to it until it passes."
        stage == "BREAKER" || stage == "DEMOTED" ->
            "under the Strict policy it is kept out until you release it in the rejected list; under the Open policy it is " +
                "recorded here but not blocked."
        else -> "it is tested again after ${60} minutes on newer candles; no permanent ban."
    }
}

/** Which filters turn the most ideas away, which act alone and which never do. Reporting only: nothing is loosened here. */
object FilterDiagnostics {
    data class FilterStat(val filter: String, val blocked: Int, val onlyBlocker: Int, val nearMisses: Int, val shortfalls: Int)

    /** A filter needs this many blocks before a conclusion about it is drawn. */
    const val MIN_BLOCKS = 10
    /** Share of a filter's blocks that are near misses at which it is reported as possibly too tight. */
    const val TIGHT_SHARE = 0.3

    fun stats(ideas: List<List<Finding>>): List<FilterStat> {
        val names = ideas.flatMap { f -> f.map { it.filter } }.distinct()
        return names.map { name ->
            val hit = ideas.filter { f -> f.any { it.filter == name } }
            FilterStat(name, hit.size,
                hit.count { f -> f.map { it.filter }.distinct().size == 1 },
                hit.count { f -> f.any { it.filter == name && it.nearMiss } },
                hit.count { f -> f.any { it.filter == name && it.kind == FindingKind.EVIDENCE_SHORTFALL } })
        }.sortedByDescending { it.blocked }
    }

    /** Set by the app to the findings of every recorded idea, so that reports can include the summary. */
    @Volatile var source: (() -> List<List<Finding>>)? = null

    fun current(): List<String> = source?.let { report(it()) } ?: emptyList()

    fun report(ideas: List<List<Finding>>): List<String> {
        val judged = ideas.filter { it.isNotEmpty() }
        if (judged.isEmpty()) return listOf("No discarded ideas carry filter evidence yet.")
        val insufficient = judged.count { Evidence.classify(it) == EvidenceClass.INSUFFICIENT_EVIDENCE }
        val out = arrayListOf("${judged.size} discarded idea(s): $insufficient for lack of evidence, ${judged.size - insufficient} on measured failure.")
        for (s in stats(judged)) {
            val notes = ArrayList<String>()
            if (s.blocked >= MIN_BLOCKS && s.onlyBlocker == 0) notes += "never the only blocker, so it is redundant with other filters on this data"
            if (s.blocked >= MIN_BLOCKS && s.nearMisses.toDouble() / s.blocked >= TIGHT_SHARE) notes += "many near misses, so it may be too tight"
            if (s.blocked >= MIN_BLOCKS && s.shortfalls == s.blocked) notes += "blocks only for lack of data"
            out += "${s.filter}: stopped ${s.blocked}, alone ${s.onlyBlocker}, near misses ${s.nearMisses}" +
                if (notes.isEmpty()) "" else " -> ${notes.joinToString("; ")}"
        }
        return out
    }
}
