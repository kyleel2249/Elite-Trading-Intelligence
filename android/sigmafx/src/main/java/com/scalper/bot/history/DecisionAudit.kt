package com.scalper.bot.history

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors

/**
 * How one evaluation or step ended. NO_OPPORTUNITY means the market offered nothing; REJECTED means something was
 * offered and a named agent or rule refused it; TECHNICAL_FAILURE means data, network or exchange stopped the work.
 */
enum class AuditOutcome(val label: String) {
    PASSED("Passed"), NO_OPPORTUNITY("No opportunity"), REJECTED("Rejected"),
    TECHNICAL_FAILURE("Technical failure"), UNCONFIRMED("Outcome unconfirmed"), EXECUTED("Executed")
}

enum class AuditStage { EVALUATION, SIGNAL, GATE, ORDER, EXCHANGE, PROTECTION, EXIT, SYSTEM }

/** One validation condition. [passed] is null when it is information rather than a pass/fail test. */
data class AuditCondition(val name: String, val passed: Boolean?, val detail: String = "")

data class AuditRecord(
    val atMs: Long,
    val mode: String,
    val symbol: String,
    /** The exact agent, bot, council member or rule that decided. */
    val agent: String,
    val stage: AuditStage,
    val outcome: AuditOutcome,
    val reason: String,
    val conditions: List<AuditCondition> = emptyList(),
    /** Links everything from one signal to its exchange confirmation and exit. */
    val flowId: String? = null,
    /** Number of identical evaluations this record stands for. */
    val repeats: Int = 1,
    val firstAtMs: Long = atMs,
    /** Identity of the market condition; records with different states are never merged as repeats. */
    val stateKey: String = ""
)

object AuditCodec {
    fun encode(r: AuditRecord): String = JSONObject()
        .put("at", r.atMs).put("first", r.firstAtMs).put("mode", r.mode).put("sym", r.symbol).put("agent", r.agent)
        .put("stage", r.stage.name).put("out", r.outcome.name).put("why", r.reason).put("flow", r.flowId ?: JSONObject.NULL).put("n", r.repeats).put("st", r.stateKey)
        .put("cond", JSONArray(r.conditions.map { JSONObject().put("n", it.name).put("p", it.passed ?: JSONObject.NULL).put("d", it.detail) }))
        .toString()

    fun decode(line: String): AuditRecord? = try {
        val o = JSONObject(line)
        val c = o.getJSONArray("cond")
        AuditRecord(
            o.getLong("at"), o.getString("mode"), o.getString("sym"), o.getString("agent"),
            AuditStage.valueOf(o.getString("stage")), AuditOutcome.valueOf(o.getString("out")), o.getString("why"),
            (0 until c.length()).map { i ->
                val x = c.getJSONObject(i)
                AuditCondition(x.getString("n"), if (x.isNull("p")) null else x.getBoolean("p"), x.optString("d"))
            },
            if (o.isNull("flow")) null else o.getString("flow"), o.optInt("n", 1), o.optLong("first", o.getLong("at")), o.optString("st")
        )
    } catch (_: Exception) {
        null
    }
}

/**
 * Process-wide decision trail, one JSON line per record in a file per day. The first occurrence of an evaluation is
 * written at once; identical repeats are counted and written as one summary when the answer changes, every 15 minutes,
 * or before a report is read, so every evaluation is accounted for without millions of duplicate lines.
 */
object DecisionAudit {
    private const val SUMMARY_MS = 15 * 60_000L
    private const val KEEP_DAYS = 30L
    private const val MAX_FLOWS = 600

    private class Run(val fingerprint: String, var latest: AuditRecord, var pending: Int, var since: Long)

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "decision-audit").apply { isDaemon = true } }
    @Volatile private var dir: File? = null
    private val runs = HashMap<String, Run>()
    private val symbolFlows = HashMap<String, Pair<String, Long>>()
    private val keyFlows = LinkedHashMap<String, String>()

    @Synchronized
    fun init(folder: File) {
        if (dir != null) return
        folder.mkdirs()
        dir = folder
        val oldest = LocalDate.now().minusDays(KEEP_DAYS).toString()
        folder.listFiles()?.filter { it.name.endsWith(".jsonl") && it.name.removeSuffix(".jsonl") < oldest }?.forEach { it.delete() }
    }

    /** Tests only. */
    @Synchronized
    internal fun reset(folder: File?) {
        if (dir != null) flushWriter()
        runs.clear(); symbolFlows.clear(); keyFlows.clear()
        dir = null
        if (folder != null) init(folder)
    }

    /** Starts a new lifecycle for a signal on [symbol]. */
    @Synchronized
    fun newFlow(symbol: String): String =
        "$symbol-${UUID.randomUUID().toString().take(8)}".also { symbolFlows[symbol] = it to System.currentTimeMillis() }

    /** The lifecycle now in progress on [symbol]; a signal older than five minutes never adopts a later order. */
    @Synchronized fun flowFor(symbol: String): String? =
        symbolFlows[symbol]?.takeIf { System.currentTimeMillis() - it.second < 5 * 60_000L }?.first

    /** Remembers which lifecycle an order id or position id belongs to. */
    @Synchronized
    fun bind(key: String, flowId: String) {
        keyFlows[key] = flowId
        while (keyFlows.size > MAX_FLOWS) keyFlows.remove(keyFlows.keys.first())
    }

    @Synchronized fun flowOf(key: String): String? = keyFlows[key]

    @Synchronized
    fun record(r: AuditRecord) {
        if (dir == null) return
        // Lifecycle steps are never merged: each one happened once.
        if (r.flowId != null || r.stage == AuditStage.ORDER || r.stage == AuditStage.EXCHANGE) return write(r)
        val key = "${r.mode}|${r.symbol}|${r.agent}|${r.stage}"
        val fingerprint = r.outcome.name + "|" + shape(r.reason) + "|" + r.conditions.filter { it.passed == false }.joinToString { shape(it.name) } + "|" + r.stateKey
        val run = runs[key]
        if (run != null && run.fingerprint == fingerprint) {
            run.pending++
            run.latest = r
            if (r.atMs - run.since >= SUMMARY_MS) summarise(run, r.atMs)
            return
        }
        if (run != null) summarise(run, r.atMs)
        runs[key] = Run(fingerprint, r, 0, r.atMs)
        write(r)
    }

    private fun summarise(run: Run, now: Long) {
        if (run.pending > 0) write(run.latest.copy(repeats = run.pending, firstAtMs = run.since))
        run.pending = 0
        run.since = now
    }

    private fun shape(text: String) = text.replace(Regex("[0-9]+([.:][0-9]+)*"), "#")

    private fun write(r: AuditRecord) {
        val folder = dir ?: return
        writer.execute {
            try {
                val day = Instant.ofEpochMilli(r.atMs).atZone(ZoneId.systemDefault()).toLocalDate()
                File(folder, "$day.jsonl").appendText(AuditCodec.encode(r) + "\n")
            } catch (_: Exception) { /* the audit must never stop trading */ }
        }
    }

    private fun flushWriter() { writer.submit {}.get() }

    /** Records stamped in [fromMs]..[toMs], oldest first, including counted repeats. Call off the main thread. */
    fun between(fromMs: Long, toMs: Long): List<AuditRecord> {
        synchronized(this) {
            val now = System.currentTimeMillis()
            runs.values.forEach { summarise(it, now) }
        }
        val folder = dir ?: return emptyList()
        flushWriter()
        val zone = ZoneId.systemDefault()
        fun day(ms: Long) = Instant.ofEpochMilli(ms.coerceIn(0L, 4_000_000_000_000L)).atZone(zone).toLocalDate().toString()
        val first = day(fromMs)
        val last = day(toMs)
        return (folder.listFiles() ?: emptyArray())
            .filter { it.name.endsWith(".jsonl") && it.name.removeSuffix(".jsonl") in first..last }
            .sortedBy { it.name }
            .flatMap { f -> f.readLines().mapNotNull(AuditCodec::decode) }
            .filter { it.atMs in fromMs..toMs }
            .sortedBy { it.atMs }
    }
}

/** Reads an order or error message: did something break, or did a rule say no, and which one. */
object AuditClassifier {
    private val technical = Regex(
        "unreachable|offline|timed? ?out|timeout|HTTP [0-9]|not signed in|sign in|unavailable|no live price|no fresh|API keys|not configured|" +
            "could not|failed|unknown|uncertain|network|egress|refusing|rate limit|stale|no candles|data error|rules are|not saved",
        RegexOption.IGNORE_CASE
    )

    fun outcome(message: String): AuditOutcome =
        if (technical.containsMatchIn(message)) AuditOutcome.TECHNICAL_FAILURE else AuditOutcome.REJECTED

    private val agents = listOf(
        "Governance refused" to "Governance (Critic, rejected registry, evidence vote)", "council" to "Trade council", "safety gate" to "Safety gate", "Department order" to "Department approval",
        "FX retest agent order" to "Retest session approval", "risk guard" to "Risk guard", "ranking" to "Weekend strategy ranking",
        "weekend" to "Weekend rule", "Saturday" to "Weekend rule", "Duplicate" to "Duplicate-order guard",
        "session strategy cycle" to "Central session strategy cycle", "strategy version" to "Central session strategy cycle",
        "not traded" to "Pair selection", "Direct fallback" to "Execution route", "backend" to "Backend execution route",
        "Bitget" to "Bitget exchange"
    )

    fun agent(message: String): String = agents.firstOrNull { message.contains(it.first, ignoreCase = true) }?.second ?: "Execution router"
}

/** The decision audit as report text. */
object AuditReport {
    private fun distinctConditions(records: List<AuditRecord>): Int = records
        .map { r -> "${r.mode}|${r.symbol}|${r.agent}|" + r.stateKey.ifEmpty { r.reason.replace(Regex("[0-9]+([.:][0-9]+)*"), "#") } }
        .distinct().size

    fun lines(records: List<AuditRecord>, zone: ZoneId): Sequence<String> = sequence {
        yield("Sigmael Auto Trade - DECISION AUDIT (what was evaluated, who decided, and why)")
        if (records.isEmpty()) {
            yield("No evaluations were recorded in this period. The bots were not running, or nothing was due to be checked.")
            return@sequence
        }
        fun count(list: List<AuditRecord>) = list.sumOf { it.repeats }
        yield("")
        yield("1. OUTCOMES (identical repeats are counted)")
        AuditOutcome.values().forEach { o -> yield("  ${o.label}: ${count(records.filter { it.outcome == o })}") }

        val executed = records.filter { it.stage == AuditStage.EXCHANGE && it.outcome == AuditOutcome.EXECUTED }
        val broke = records.filter { it.outcome == AuditOutcome.TECHNICAL_FAILURE || it.outcome == AuditOutcome.UNCONFIRMED }
        val refused = records.filter { it.outcome == AuditOutcome.REJECTED }
        yield("")
        yield("2. NO OPPORTUNITY OR SOMETHING BROKEN?")
        yield("  Confirmed executions: ${executed.size}")
        val idle = records.filter { it.outcome == AuditOutcome.NO_OPPORTUNITY }
        yield("  Genuine absence of opportunity: ${count(idle)} evaluation(s) found nothing to trade.")
        if (idle.isNotEmpty()) yield("  Distinct market conditions behind them: ${distinctConditions(idle)} (repeat observations are not separate opportunities).")
        yield("  Opportunities or checks refused by an agent or rule: ${count(refused)}")
        yield("  Technical failures or unconfirmed outcomes: ${count(broke)}" + if (broke.isEmpty()) " (none recorded)" else " - these need attention, they are not market conditions.")

        for ((number, title, list) in listOf(Triple(3, "REJECTIONS BY RESPONSIBLE AGENT", refused), Triple(4, "TECHNICAL FAILURES BY SOURCE", broke))) {
            yield("")
            yield("$number. $title")
            if (list.isEmpty()) yield("  none")
            list.groupBy { it.agent }.entries.sortedByDescending { count(it.value) }.forEach { (agent, own) ->
                yield("  $agent: ${count(own)}")
                own.groupBy { it.reason.replace(Regex("[0-9]+([.:][0-9]+)*"), "#") }.values.sortedByDescending { count(it) }.take(8).forEach { same ->
                    val sample = same.last()
                    yield("      x${count(same)} [${sample.mode} ${sample.symbol}] ${sample.reason}")
                    sample.conditions.filter { it.passed == false }.take(8).forEach { yield("          failed: ${it.name} ${it.detail}".trimEnd()) }
                }
            }
        }

        val flows = records.filter { it.flowId != null }.groupBy { it.flowId!! }
        yield("")
        yield("5. LIFECYCLES: SIGNAL TO EXCHANGE CONFIRMATION (${flows.size})")
        flows.values.sortedBy { it.first().atMs }.forEach { steps ->
            val head = steps.first()
            val end = when {
                steps.any { it.stage == AuditStage.EXIT } -> "closed"
                steps.any { it.stage == AuditStage.PROTECTION && it.outcome == AuditOutcome.EXECUTED } -> "protected on the exchange"
                steps.any { it.stage == AuditStage.EXCHANGE && it.outcome == AuditOutcome.EXECUTED } -> "execution confirmed"
                steps.any { it.outcome == AuditOutcome.UNCONFIRMED } -> "OUTCOME UNCONFIRMED"
                steps.any { it.outcome == AuditOutcome.TECHNICAL_FAILURE } -> "stopped by a technical failure"
                steps.any { it.outcome == AuditOutcome.REJECTED } -> "rejected"
                else -> "no order recorded"
            }
            yield("")
            yield("  ${head.flowId}  ${head.mode} ${head.symbol}: $end")
            steps.forEach { yield("    ${ReportFormat.time(it.atMs, zone)}  ${it.stage} / ${it.outcome.label} - ${it.agent}: ${it.reason}") }
        }

        yield("")
        yield("6. EVERY EVALUATION AND DECISION")
        records.forEach { r ->
            val times = if (r.repeats > 1) "  (${r.repeats} more times since ${ReportFormat.time(r.firstAtMs, zone)})" else ""
            yield("${ReportFormat.time(r.atMs, zone)}  [${r.mode}] ${r.symbol}  ${r.agent}  ${r.stage} / ${r.outcome.label}$times")
            yield("    why: ${r.reason}")
            r.conditions.forEach { c ->
                val mark = when (c.passed) { true -> "PASS"; false -> "FAIL"; null -> "INFO" }
                yield("    $mark ${c.name}${if (c.detail.isBlank()) "" else ": ${c.detail}"}")
            }
        }
    }
}
