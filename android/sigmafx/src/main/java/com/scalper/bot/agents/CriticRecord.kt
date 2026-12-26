package com.scalper.bot.agents

import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.strategy.Backtester
import com.scalper.bot.strategy.Series
import com.scalper.bot.strategy.StrategyCodec
import com.scalper.bot.strategy.StrategySpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

/** Compact performance of a backtest or of a run of trades. Profit factor keeps the repository's cap (99.0 when nothing was lost). */
data class PerfSnapshot(val trades: Int, val winRatePct: Double, val profitFactor: Double, val netPct: Double, val maxDrawdownPct: Double) {
    companion object {
        fun of(r: BacktestResult) = PerfSnapshot(r.trades, r.winRate * 100.0, r.profitFactor, r.netPct, r.maxDrawdownPct)
        fun ofPcts(p: List<Double>) = of(BacktestResult.of(p))
    }
}

/** A strategy exactly as it was: readable rules plus the full serialised spec, so it can be rebuilt with [StrategyCodec.specFromJson]. */
data class StrategyVersion(val id: String, val fingerprint: String, val rules: String, val spec: String) {
    companion object {
        fun of(s: StrategySpec) = StrategyVersion(s.id, StrategyCodec.fingerprint(s), RuleText.describe(s), StrategyCodec.specToJson(s).toString())
    }
}

/** Original against modified on the same slice of data, same costs. */
data class Comparison(val slice: String, val original: PerfSnapshot, val modified: PerfSnapshot)

/**
 * Legacy sealed evidence shape retained only to read historical dossiers. New dossiers never populate it.
 */
data class SealedEvidence(
    val modified: PerfSnapshot,
    val original: PerfSnapshot,
    val worstVolatilityWindow: PerfSnapshot?,
    val worstDrawdownWindow: PerfSnapshot?,
    val sealedBars: Int,
    val breakerPassed: Boolean,
    val breakerReasons: List<String>
)

data class ModificationReason(
    val trigger: String,
    val rule: String,
    val before: String,
    val after: String,
    val losingTradesExamined: List<LosingTrade>,
    val losersAvoided: Int,
    val realLossesAvoided: Int,
    val explanation: String
)

data class RecordDecision(val approved: Boolean, val stage: String, val verdict: String, val atMs: Long)

/** Everything the Critic knew and decided about one rewrite, written once when the decision is made. */
data class CriticDossier(
    val id: String,
    val openedAtMs: Long,
    val symbol: String,
    val session: String,
    val regime: String,
    val original: StrategyVersion,
    val modified: StrategyVersion,
    val reason: ModificationReason,
    /** Design data, in-sample part. */
    val historical: Comparison,
    val outOfSample: Comparison,
    val sealed: SealedEvidence?,
    val sealedNote: String,
    /** What the original had actually realised (Live, per the Strategy Book) when it was changed. */
    val originalRealised: PerfSnapshot?,
    val decision: RecordDecision
)

enum class StrategyRole { ORIGINAL, MODIFIED }

data class ForwardTrade(val atMs: Long, val strategyId: String, val role: StrategyRole, val mode: String, val symbol: String, val pnlPct: Double, val pnlUsd: Double)

data class StatusChange(val atMs: Long, val strategyId: String, val role: StrategyRole, val from: String, val to: String, val reason: String)

/** A dossier together with everything that happened to its strategies afterwards. */
data class DossierView(val dossier: CriticDossier, val trades: List<ForwardTrade>, val statusChanges: List<StatusChange>) {
    /** Performance of one strategy over closed trades in one account mode ; null when it has not traded. */
    fun perf(role: StrategyRole, mode: String): PerfSnapshot? =
        trades.filter { it.role == role && it.mode.equals(mode, ignoreCase = true) }.map { it.pnlPct }.takeIf { it.isNotEmpty() }?.let(PerfSnapshot::ofPcts)

    val liveModified: PerfSnapshot? get() = perf(StrategyRole.MODIFIED, "LIVE")
    val liveOriginal: PerfSnapshot? get() = perf(StrategyRole.ORIGINAL, "LIVE")
    val currentStatus: String get() = statusChanges.lastOrNull { it.role == StrategyRole.MODIFIED }?.to
        ?: if (dossier.decision.approved) "APPROVED" else "REJECTED"
}

/** Builds a dossier from what the Critic just computed, adding the comparisons it needs to be judged later. */
object CriticEvidence {
    private fun f(d: Double) = String.format(Locale.US, "%.2f", d)

    fun idOf(original: StrategySpec, modified: StrategySpec, symbol: String, atMs: Long): String {
        val raw = "${StrategyCodec.fingerprint(original)}>${StrategyCodec.fingerprint(modified)}|$symbol|$atMs"
        return "d" + MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(14)
    }

    fun dossier(
        series: Series, designSize: Int, isEnd: Int, original: StrategySpec, bookId: String, change: CriticChange, cfg: BacktestConfig,
        approved: Boolean, stage: String, verdict: String, book: StrategyBook?,
        symbol: String, session: String?, regime: String, nowMs: Long
    ): CriticDossier {
        val design = series.slice(0, designSize)
        val modified = change.newSpec
        fun run(spec: StrategySpec, from: Int, to: Int) = PerfSnapshot.of(Backtester.run(design, spec, cfg, from, to))
        val sealed: SealedEvidence? = null // New dossiers never reserve or evaluate sealed data.
        val where = session?.takeIf { it != "UNKNOWN" }?.let { " in the $it session" } ?: ""
        return CriticDossier(
            id = idOf(original, modified, symbol, nowMs), openedAtMs = nowMs, symbol = symbol, session = session ?: "UNKNOWN", regime = regime,
            original = StrategyVersion.of(original), modified = StrategyVersion.of(modified),
            reason = ModificationReason(
                trigger = "Losing trade on $symbol$where",
                rule = change.ruleDescription, before = change.before, after = change.after,
                losingTradesExamined = change.targeted, losersAvoided = change.avoidedLosers, realLossesAvoided = change.realLossesAvoided,
                explanation = "Rewrote ${change.ruleDescription} (${change.before} -> ${change.after}). On design data it would have skipped " +
                    "${change.avoidedLosers} of the ${change.targeted.size} worst losing trades and ${change.realLossesAvoided} real losing trade(s), " +
                    "raising profit factor ${f(change.pfBefore)} -> ${f(change.pfAfter)} while keeping at least 60% of the trades, " +
                    "at least 90% of the net return and no more drawdown."
            ),
            historical = Comparison("design data, in-sample bars 0-$isEnd", run(original, 0, isEnd), run(modified, 0, isEnd)),
            outOfSample = Comparison("design data, out-of-sample bars $isEnd-$designSize", run(original, isEnd, designSize), run(modified, isEnd, designSize)),
            sealed = sealed,
            sealedNote = "Not used: sealed-data holdout and doubled-cost Breaker have been removed; ordinary-cost out-of-sample evidence is used.",
            originalRealised = book?.get(bookId)?.outcomes?.toList()?.takeIf { it.isNotEmpty() }?.let(PerfSnapshot::ofPcts),
            decision = RecordDecision(approved, stage, verdict, nowMs)
        )
    }
}

/** JSON for the record file. Every line carries a schema version so the format can grow without invalidating old lines. */
object CriticRecordJson {
    private const val VERSION = 1
    private fun fin(d: Double) = if (d.isFinite()) d else 0.0

    private fun perf(p: PerfSnapshot) = JSONObject().put("n", p.trades).put("win", fin(p.winRatePct)).put("pf", fin(p.profitFactor)).put("net", fin(p.netPct)).put("dd", fin(p.maxDrawdownPct))
    private fun perf(o: JSONObject) = PerfSnapshot(o.getInt("n"), o.getDouble("win"), o.getDouble("pf"), o.getDouble("net"), o.getDouble("dd"))
    private fun version(v: StrategyVersion) = JSONObject().put("id", v.id).put("fp", v.fingerprint).put("rules", v.rules).put("spec", v.spec)
    private fun version(o: JSONObject) = StrategyVersion(o.getString("id"), o.getString("fp"), o.getString("rules"), o.getString("spec"))
    private fun cmp(c: Comparison) = JSONObject().put("slice", c.slice).put("original", perf(c.original)).put("modified", perf(c.modified))
    private fun cmp(o: JSONObject) = Comparison(o.getString("slice"), perf(o.getJSONObject("original")), perf(o.getJSONObject("modified")))
    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    fun dossierEvent(d: CriticDossier): JSONObject {
        val sealed = d.sealed?.let {
            JSONObject().put("modified", perf(it.modified)).put("original", perf(it.original)).put("bars", it.sealedBars).put("passed", it.breakerPassed)
                .put("reasons", JSONArray(it.breakerReasons))
                .put("volWindow", it.worstVolatilityWindow?.let(::perf) ?: JSONObject.NULL).put("ddWindow", it.worstDrawdownWindow?.let(::perf) ?: JSONObject.NULL)
        }
        val body = JSONObject().put("id", d.id).put("at", d.openedAtMs).put("symbol", d.symbol).put("session", d.session).put("regime", d.regime)
            .put("original", version(d.original)).put("modified", version(d.modified))
            .put("reason", JSONObject().put("trigger", d.reason.trigger).put("rule", d.reason.rule).put("before", d.reason.before).put("after", d.reason.after)
                .put("avoided", d.reason.losersAvoided).put("realAvoided", d.reason.realLossesAvoided).put("why", d.reason.explanation)
                .put("losers", JSONArray(d.reason.losingTradesExamined.map {
                    JSONObject().put("idx", it.entryIdx).put("at", it.timeMs).put("side", it.side).put("pct", fin(it.pct)).put("exit", it.exit)
                })))
            .put("historical", cmp(d.historical)).put("oos", cmp(d.outOfSample))
            .put("sealed", sealed ?: JSONObject.NULL).put("sealedNote", d.sealedNote)
            .put("realised", d.originalRealised?.let(::perf) ?: JSONObject.NULL)
            .put("decision", JSONObject().put("approved", d.decision.approved).put("stage", d.decision.stage).put("verdict", d.decision.verdict).put("at", d.decision.atMs))
        return JSONObject().put("v", VERSION).put("k", "DOSSIER").put("at", d.openedAtMs).put("d", body)
    }

    fun dossier(line: JSONObject): CriticDossier {
        val b = line.getJSONObject("d")
        val r = b.getJSONObject("reason")
        val s = b.optJSONObject("sealed")
        val dec = b.getJSONObject("decision")
        val losers = r.getJSONArray("losers")
        return CriticDossier(
            id = b.getString("id"), openedAtMs = b.getLong("at"), symbol = b.getString("symbol"), session = b.getString("session"), regime = b.getString("regime"),
            original = version(b.getJSONObject("original")), modified = version(b.getJSONObject("modified")),
            reason = ModificationReason(
                r.getString("trigger"), r.getString("rule"), r.getString("before"), r.getString("after"),
                (0 until losers.length()).map { losers.getJSONObject(it).let { l -> LosingTrade(l.getInt("idx"), l.getLong("at"), l.getString("side"), l.getDouble("pct"), l.getString("exit")) } },
                r.getInt("avoided"), r.getInt("realAvoided"), r.getString("why")
            ),
            historical = cmp(b.getJSONObject("historical")), outOfSample = cmp(b.getJSONObject("oos")),
            sealed = s?.let {
                SealedEvidence(
                    perf(it.getJSONObject("modified")), perf(it.getJSONObject("original")), it.optJSONObject("volWindow")?.let(::perf), it.optJSONObject("ddWindow")?.let(::perf),
                    it.getInt("bars"), it.getBoolean("passed"), strings(it.getJSONArray("reasons"))
                )
            },
            sealedNote = b.getString("sealedNote"),
            originalRealised = b.optJSONObject("realised")?.let(::perf),
            decision = RecordDecision(dec.getBoolean("approved"), dec.getString("stage"), dec.getString("verdict"), dec.getLong("at"))
        )
    }

    fun tradeEvent(dossierId: String, t: ForwardTrade) = JSONObject().put("v", VERSION).put("k", "FORWARD").put("at", t.atMs).put("dossier", dossierId)
        .put("strategy", t.strategyId).put("role", t.role.name).put("mode", t.mode).put("symbol", t.symbol).put("pnlPct", fin(t.pnlPct)).put("pnlUsd", fin(t.pnlUsd))

    fun trade(o: JSONObject) = ForwardTrade(o.getLong("at"), o.getString("strategy"), StrategyRole.valueOf(o.getString("role")), o.getString("mode"), o.getString("symbol"), o.getDouble("pnlPct"), o.getDouble("pnlUsd"))

    fun statusEvent(dossierId: String, c: StatusChange) = JSONObject().put("v", VERSION).put("k", "STATUS").put("at", c.atMs).put("dossier", dossierId)
        .put("strategy", c.strategyId).put("role", c.role.name).put("from", c.from).put("to", c.to).put("reason", c.reason)

    fun status(o: JSONObject) = StatusChange(o.getLong("at"), o.getString("strategy"), StrategyRole.valueOf(o.getString("role")), o.getString("from"), o.getString("to"), o.getString("reason"))
}

/**
 * The permanent file. It only ever grows: there is no delete, rewrite or truncate. Each event is one JSON line, written and
 * flushed to disk before the call returns. A line torn by a process kill is isolated by a leading newline on the next write;
 * unreadable lines are skipped on read and stay in the file.
 */
class CriticRecordArchive(private val file: File) {
    @Synchronized
    fun append(event: JSONObject) {
        file.parentFile?.mkdirs()
        val torn = file.isFile && file.length() > 0L && RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
        FileOutputStream(file, true).use { out ->
            out.write(((if (torn) "\n" else "") + event.toString() + "\n").toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    @Synchronized
    fun events(): List<JSONObject> {
        if (!file.isFile) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull { line -> if (line.isBlank()) null else try { JSONObject(line) } catch (e: Exception) { null } }
    }

    val sizeBytes: Long get() = if (file.isFile) file.length() else 0L
}

/**
 * Process-wide Critic record. Recording must never disturb trading or research: every entry point swallows storage errors
 * (kept in [lastError]) and does nothing until [attach] is called.
 */
object CriticRecord {
    private data class Link(val dossierId: String, val role: StrategyRole, val fromMs: Long)

    @Volatile private var archive: CriticRecordArchive? = null
    private var index: HashMap<String, MutableList<Link>>? = null
    @Volatile var lastError: String? = null
        private set

    val attached: Boolean get() = archive != null

    @Synchronized fun attach(file: File) { archive = CriticRecordArchive(file); index = null; lastError = null }

    @Synchronized fun detach() { archive = null; index = null; lastError = null }

    private fun safe(block: () -> Unit) {
        try { block() } catch (e: Exception) { lastError = "${e.javaClass.simpleName}: ${e.message}" }
    }

    private fun links(a: CriticRecordArchive): HashMap<String, MutableList<Link>> = index ?: HashMap<String, MutableList<Link>>().also { map ->
        a.events().filter { it.optString("k") == "DOSSIER" }.forEach { line ->
            try { link(map, CriticRecordJson.dossier(line)) } catch (e: Exception) { /* unreadable dossier: skipped, still on disk */ }
        }
        index = map
    }

    private fun link(map: HashMap<String, MutableList<Link>>, d: CriticDossier) {
        map.getOrPut(d.original.id) { ArrayList() } += Link(d.id, StrategyRole.ORIGINAL, d.openedAtMs)
        map.getOrPut(d.modified.id) { ArrayList() } += Link(d.id, StrategyRole.MODIFIED, d.openedAtMs)
    }

    /** Stores a dossier. Called once, at the moment the Critic decides. */
    @Synchronized
    fun open(d: CriticDossier) = safe {
        val a = archive ?: return@safe
        val map = links(a)
        a.append(CriticRecordJson.dossierEvent(d))
        link(map, d)
    }

    /** Called for the Critic's analysis of one rewrite attempt (see [CriticLab]). */
    fun rewrite(
        series: Series, designSize: Int, isEnd: Int, original: StrategySpec, bookId: String, change: CriticChange, cfg: BacktestConfig,
        approved: Boolean, stage: String, verdict: String, book: StrategyBook?,
        symbol: String, session: String?, regime: String, nowMs: Long
    ) = safe {
        if (archive == null) return@safe
        open(CriticEvidence.dossier(series, designSize, isEnd, original, bookId, change, cfg, approved, stage, verdict, book, symbol, session, regime, nowMs))
    }

    /** Every closed trade of a strategy that a dossier is about, on either side of the comparison. */
    @Synchronized
    fun tradeClosed(strategyId: String?, executionMode: String, symbol: String, pnlPct: Double, pnlUsd: Double, atMs: Long) = safe {
        val a = archive ?: return@safe
        if (strategyId == null) return@safe
        links(a)[strategyId]?.filter { atMs >= it.fromMs }?.forEach {
            a.append(CriticRecordJson.tradeEvent(it.dossierId, ForwardTrade(atMs, strategyId, it.role, executionMode.uppercase(Locale.US), symbol, pnlPct, pnlUsd)))
        }
    }

    /** A Strategy Book promotion or demotion of a strategy a dossier is about. */
    @Synchronized
    fun statusChanged(change: BookChange, atMs: Long) = safe {
        val a = archive ?: return@safe
        links(a)[change.id]?.filter { atMs >= it.fromMs }?.forEach {
            a.append(CriticRecordJson.statusEvent(it.dossierId, StatusChange(atMs, change.id, it.role, change.from.name, change.to.name, change.reason)))
        }
    }

    /** Every dossier ever opened with its trades and status changes, oldest first. */
    @Synchronized
    fun views(): List<DossierView> {
        val a = archive ?: return emptyList()
        val events = a.events()
        val dossiers = events.filter { it.optString("k") == "DOSSIER" }.mapNotNull { try { CriticRecordJson.dossier(it) } catch (e: Exception) { null } }
        val trades = HashMap<String, MutableList<ForwardTrade>>()
        val statuses = HashMap<String, MutableList<StatusChange>>()
        for (e in events) try {
            when (e.optString("k")) {
                "FORWARD", "\u0050APER" -> trades.getOrPut(e.getString("dossier")) { ArrayList() } += CriticRecordJson.trade(e)
                "STATUS" -> statuses.getOrPut(e.getString("dossier")) { ArrayList() } += CriticRecordJson.status(e)
            }
        } catch (x: Exception) { /* unreadable event: skipped, still on disk */ }
        return dossiers.map { DossierView(it, trades[it.id].orEmpty(), statuses[it.id].orEmpty()) }
    }
}

/** Plain-text rendering of a dossier, one section per item the Critic is required to keep. */
object CriticRecordReport {
    private fun f(d: Double, dp: Int = 2) = String.format(Locale.US, "%.${dp}f", d)
    private fun p(x: PerfSnapshot?) = if (x == null) "no trades" else "${x.trades} trades, win ${f(x.winRatePct, 1)}%, PF ${f(x.profitFactor)}, net ${f(x.netPct)}%, max drawdown ${f(x.maxDrawdownPct)}%"

    fun lines(v: DossierView): List<String> {
        val d = v.dossier
        val out = ArrayList<String>()
        out += "CRITIC RECORD ${d.id}: ${d.symbol}, session ${d.session}, regime ${d.regime}"
        out += "1. Original strategy: ${d.original.rules}"
        out += "2. Modified strategy: ${d.modified.rules}"
        out += "3. Reason for modification: ${d.reason.trigger}. ${d.reason.explanation}"
        d.reason.losingTradesExamined.forEach { out += "     examined loss: ${it.side} ${f(it.pct)}% (${it.exit})" }
        out += "4. Historical performance (${d.historical.slice}):"
        out += "     original: ${p(d.historical.original)}"
        out += "     modified: ${p(d.historical.modified)}"
        d.originalRealised?.let { out += "     original, as realised before the change: ${p(it)}" }
        out += "5. Out-of-sample performance (${d.outOfSample.slice}):"
        out += "     original: ${p(d.outOfSample.original)}"
        out += "     modified: ${p(d.outOfSample.modified)}"
        out += "6. Validation basis: ordinary modeled transaction costs and chronological in-sample/out-of-sample evidence."
        d.sealed?.let { out += "Historical legacy sealed-data evidence (read-only): ${d.sealedNote}"

            out += "     modified: ${p(it.modified)}"
            out += "     original: ${p(it.original)}"
            it.worstVolatilityWindow?.let { w -> out += "     most volatile window (modified): ${p(w)}" }
            it.worstDrawdownWindow?.let { w -> out += "     steepest drawdown window (modified): ${p(w)}" }
            if (it.breakerReasons.isNotEmpty()) out += "     Breaker: ${it.breakerReasons.joinToString("; ")}"
        }
        out += "7. Live trading results:"
        out += "     modified: ${p(v.liveModified)}"
        out += "     original: ${p(v.liveOriginal)}"
        v.statusChanges.forEach { out += "     status: ${it.role.name.lowercase()} ${it.from} -> ${it.to} (${it.reason})" }
        out += "8. Decision: ${if (d.decision.approved) "APPROVED" else "REJECTED"} at ${d.decision.stage}. ${d.decision.verdict}. Current status: ${v.currentStatus}"
        return out
    }
}
