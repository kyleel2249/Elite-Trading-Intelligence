package com.scalper.bot.trading

import com.scalper.bot.desk.MarketRegime
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.sqrt
import kotlin.math.max

/** The three consecutive stretches of history every strategy is judged on, oldest first. */
enum class Segment(val label: String) { HISTORICAL("Historical"), VALIDATION("Validation"), UNSEEN("Unseen") }

/** What the strategy is expected to do on data it was not chosen on (validation plus unseen trades). */
data class Expectation(val trades: Int, val averagePct: Double, val winRatePct: Double, val stdevPct: Double)

/**
 * Outcome of testing one strategy on history. [profitableRegimes] is descriptive performance attribution by market condition only.
 */
enum class StrategyEvidenceClass {
    INSUFFICIENT_EVIDENCE, TECHNICAL_INCONCLUSIVE, GENUINE_FAILURE, PROMISING
}

/** Strategy performance is an evidence lifecycle, not a description of current market conditions. */
enum class StrategyPerformanceStatus { UNPROVEN, PROMISING, VALIDATED, FAILED }

data class ValidationReport(
    val dept: TradingDept,
    val symbol: String,
    val atMs: Long,
    val passed: Boolean,
    val reasons: List<String>,
    val profitableRegimes: Set<MarketRegime>,
    val expectation: Expectation?,
    val lines: List<String>,
    /** The failed checks with their numbers, split into thin history and measured failure. */
    val findings: List<Finding> = emptyList()
) {
    /** Older saved reports carry no findings: they keep their pass/fail and are otherwise unclassified as failures. */
    val evidence: EvidenceClass
        get() = if (passed) EvidenceClass.PASSED else if (findings.isEmpty()) EvidenceClass.FAILED else Evidence.classify(findings)

    /** Thin samples and broken measurements are never reported as genuine strategy failures. */
    val evidenceClass: StrategyEvidenceClass get() {
        if (reasons.isEmpty()) return StrategyEvidenceClass.PROMISING
        // A measured performance failure on a sufficient sample is genuine, whatever else is thin.
        if (findings.isNotEmpty() && Evidence.classify(findings) == EvidenceClass.FAILED) return StrategyEvidenceClass.GENUINE_FAILURE
        if (findings.isNotEmpty() && Evidence.classify(findings) == EvidenceClass.INSUFFICIENT_EVIDENCE &&
            findings.none { it.filter == "candle history" || it.filter == "market regimes" }) return StrategyEvidenceClass.INSUFFICIENT_EVIDENCE
        val thin = reasons.any {
            it.contains("historical trades,") || it.contains("period has") ||
                it.contains("trades on data it was not chosen on") || it.contains("trades yet")
        }
        if (thin) return StrategyEvidenceClass.INSUFFICIENT_EVIDENCE
        if (reasons.any { it.contains("no candle history") || it.contains("regimes could not be classified") }) {
            return StrategyEvidenceClass.TECHNICAL_INCONCLUSIVE
        }
        return StrategyEvidenceClass.GENUINE_FAILURE
    }

    /** Market regime is deliberately excluded from this performance classification. */
    val performanceStatus: StrategyPerformanceStatus
        get() = when {
            evidenceClass == StrategyEvidenceClass.GENUINE_FAILURE -> StrategyPerformanceStatus.FAILED
            passed -> StrategyPerformanceStatus.VALIDATED
            expectation != null && expectation.trades >= StrategyValidation.MIN_SEGMENT_TRADES &&
                expectation.averagePct > 0.0 -> StrategyPerformanceStatus.PROMISING
            else -> StrategyPerformanceStatus.UNPROVEN
        }
}

/** Conventional compounded peak-to-trough drawdown on the out-of-sample trade sequence. */
internal fun maxDrawdownPct(netPcts: List<Double>): Double? {
    if (netPcts.isEmpty() || netPcts.any { !it.isFinite() }) return null
    var equity = 1.0
    var peak = 1.0
    var worst = 0.0
    for (net in netPcts) {
        equity *= (1.0 + net / 100.0).coerceAtLeast(0.0)
        peak = max(peak, equity)
        if (peak > 0.0) worst = max(worst, (peak - equity) / peak * 100.0)
    }
    return worst
}

object StrategyValidation {
    const val MIN_TOTAL_TRADES = 15
    const val MIN_SEGMENT_TRADES = 3
    /** Must match the server Live approval minimum for independent out-of-sample observations. */
    const val MIN_FIT_FREE_TRADES = 30
    const val MIN_PROFIT_FACTOR = 1.10
    const val MIN_UNSEEN_PROFIT_FACTOR = 1.10
    /** Share of the historical average the unseen average must keep, so a result that fades on new data is refused. */
    const val MIN_UNSEEN_KEEP = 0.4
    const val MIN_REGIME_TRADES = 3
    const val MIN_ALLOWED_REGIMES = 2
    const val REGIME_MIN_PROFIT_FACTOR = 1.1
    const val MAX_OUT_OF_SAMPLE_DRAWDOWN_PCT = 20.0
    const val SPLIT_FIRST = 0.6
    const val SPLIT_SECOND = 0.8

    private fun fmt(v: Double) = String.format(Locale.US, "%.2f", v)

    private fun segmentOf(atMs: Long, first: Long, last: Long): Segment {
        val at = (atMs - first).toDouble() / (last - first).coerceAtLeast(1L)
        return when { at < SPLIT_FIRST -> Segment.HISTORICAL; at < SPLIT_SECOND -> Segment.VALIDATION; else -> Segment.UNSEEN }
    }

    /** Needs a report from [DeptBacktester], whose trades already carry fees, spread and slippage. */
    fun assess(report: BacktestReport, nowMs: Long): ValidationReport {
        val trades = report.trades
        val reasons = ArrayList<String>()
        val lines = ArrayList<String>()
        val overall = TradeStats.of(trades.map { it.netPct })
        val segments = Segment.values().associateWith { seg ->
            TradeStats.of(trades.filter { segmentOf(it.atMs, report.firstMs, report.lastMs) == seg }.map { it.netPct })
        }
        segments.forEach { (seg, s) -> lines += "${seg.label}: ${s.describe()}" }

        val findings = ArrayList<Finding>()
        // Results are only judged as good or bad once the whole history holds enough trades; thinner data is a shortfall.
        val judgeable = overall.trades >= MIN_TOTAL_TRADES
        fun short(filter: String, observed: Int, required: Int, detail: String) {
            findings += Finding(filter, FindingKind.EVIDENCE_SHORTFALL, observed.toDouble(), required.toDouble(), observed, detail)
            reasons += detail
        }
        fun bad(filter: String, observed: Double?, required: Double?, sample: Int, detail: String, judged: Boolean = judgeable) {
            if (judged) {
                findings += Finding(filter, FindingKind.PERFORMANCE_FAILURE, observed, required, sample, detail)
                reasons += detail
            } else lines += "Too few trades to hold this against the strategy: $detail"
        }

        if (report.lastMs <= report.firstMs) {
            findings += Finding("candle history", FindingKind.EVIDENCE_SHORTFALL, 0.0, null, 0, "no candle history to test on")
            reasons += "no candle history to test on"
        }
        if (overall.trades < MIN_TOTAL_TRADES) short("historical trade count", overall.trades, MIN_TOTAL_TRADES,
            "only ${overall.trades} historical trades, ${MIN_TOTAL_TRADES} needed")
        segments.forEach { (seg, s) ->
            if (s.trades < MIN_SEGMENT_TRADES) short("${seg.label.lowercase(Locale.US)} period trade count", s.trades, MIN_SEGMENT_TRADES,
                "${seg.label.lowercase(Locale.US)} period has ${s.trades} trades, $MIN_SEGMENT_TRADES needed")
        }
        val pf = overall.profitFactor
        if (overall.trades > 0 && (overall.netPct <= 0.0 || (pf != null && pf < MIN_PROFIT_FACTOR)))
            bad("profit after costs", pf, MIN_PROFIT_FACTOR, overall.trades, "not profitable after costs (${overall.describe()})")
        val fitFree = trades.filter { segmentOf(it.atMs, report.firstMs, report.lastMs) != Segment.HISTORICAL }.map { it.netPct }
        val fitFreeStats = TradeStats.of(fitFree)
        val fitFreeJudged = judgeable && fitFree.size >= MIN_FIT_FREE_TRADES
        if (fitFree.size < MIN_FIT_FREE_TRADES) short("unchosen-data trade count", fitFree.size, MIN_FIT_FREE_TRADES,
            "only ${fitFree.size} trades on data it was not chosen on, $MIN_FIT_FREE_TRADES needed")
        val validation = segments.getValue(Segment.VALIDATION)
        val unseen = segments.getValue(Segment.UNSEEN)
        if (validation.trades >= MIN_SEGMENT_TRADES && validation.netPct <= 0.0)
            bad("validation period", validation.netPct, 0.0, validation.trades, "validation period lost money", fitFreeJudged)
        if (unseen.trades >= MIN_SEGMENT_TRADES) {
            val unseenPf = unseen.profitFactor
            if (unseen.netPct <= 0.0 || (unseenPf != null && unseenPf < MIN_UNSEEN_PROFIT_FACTOR))
                bad("unseen period", unseenPf, MIN_UNSEEN_PROFIT_FACTOR, unseen.trades, "unseen period is not profitable (${unseen.describe()})", fitFreeJudged)
            val historical = segments.getValue(Segment.HISTORICAL)
            if (historical.averagePct > 0.0 && unseen.averagePct < historical.averagePct * MIN_UNSEEN_KEEP)
                bad("fade on new data", unseen.averagePct, historical.averagePct * MIN_UNSEEN_KEEP, unseen.trades,
                    "unseen average ${fmt(unseen.averagePct)}% fades from ${fmt(historical.averagePct)}%", fitFreeJudged)
        }

        // Market conditions are descriptive dimensions, not strategy performance gates.
        // Record the regime attached to each historical trade for attribution, but never fail a strategy
        // because a regime has too few samples or because the strategy has not yet proved itself there.
        val regimes = if (report.regimes.size == trades.size) trades.indices.groupBy { report.regimes[it] }.mapValues { (_, idx) -> TradeStats.of(idx.map { trades[it].netPct }) } else emptyMap()
        val allowed = HashSet<MarketRegime>()
        regimes.toSortedMap().forEach { (regime, s) ->
            lines += "market condition ${regime.name.lowercase(Locale.US).replace('_', ' ')}: ${s.describe()}"
            val regimePf = s.profitFactor
            if (s.trades >= MIN_REGIME_TRADES && s.netPct > 0.0 && (regimePf == null || regimePf >= REGIME_MIN_PROFIT_FACTOR)) allowed += regime
        }
        if (regimes.isEmpty()) lines += "market condition attribution unavailable; this does not determine strategy performance status"

        val expectation = if (fitFree.isEmpty()) null else {
            val mean = fitFreeStats.averagePct
            val variance = if (fitFree.size > 1) fitFree.sumOf { (it - mean) * (it - mean) } / (fitFree.size - 1) else 0.0
            Expectation(fitFree.size, mean, fitFreeStats.winRatePct, sqrt(variance))
        }
        expectation?.let { lines += "Expected per trade: ${fmt(it.averagePct)}% at ${it.winRatePct.toInt()}% wins (${it.trades} fit-free trades)" }
        lines += BacktestEvidence.lines(report)
        val verdict = Evidence.classify(findings)
        if (verdict != EvidenceClass.PASSED) lines += "Verdict: ${verdict.headline}"
        findings.forEach { lines += "  ${it.line()}" }
        // Measured failures are listed first, so the headline reason is never a shortfall when the strategy actually failed.
        val failedDetails = findings.filter { it.kind == FindingKind.PERFORMANCE_FAILURE }.map { it.detail }.toSet()
        val ordered = reasons.sortedBy { if (it in failedDetails) 0 else 1 }
        return ValidationReport(report.dept, report.symbol, nowMs, ordered.isEmpty(), ordered, allowed, expectation, lines, findings)
    }
}

enum class ForwardState { PENDING, ON_TRACK, DIVERGING }

data class ForwardComparison(val state: ForwardState, val expectedPct: Double?, val actualPct: Double?, val trades: Int, val message: String)

/** Compares the expected outcome with actual closed Live trades after validation. */
object ForwardCheck {
    const val MIN_TRADES = 20
    /** One-sided 95% limit: actual may sit this many standard errors under the expectation before it counts as a miss. */
    const val Z_LIMIT = 1.64

    fun compare(expectation: Expectation?, forwardNetPcts: List<Double>): ForwardComparison {
        val n = forwardNetPcts.size
        if (expectation == null) return ForwardComparison(ForwardState.PENDING, null, null, n, "no expectation: validation has not produced one")
        if (n < MIN_TRADES) return ForwardComparison(ForwardState.PENDING, expectation.averagePct, null, n, "$n/$MIN_TRADES forward trades")
        val actual = forwardNetPcts.average()
        val sd = if (n > 1) sqrt(forwardNetPcts.sumOf { (it - actual) * (it - actual) } / (n - 1)) else 0.0
        // A zero-variance or near-zero-variance forward sample must not turn a tiny mean difference into an infinite z-score.
        // Keep a 5% expectation / 0.01 percentage-point floor while retaining the measured standard error when larger.
        val seFloor = max(0.01, kotlin.math.abs(expectation.averagePct) * 0.05)
        val se = max(sd / sqrt(n.toDouble()), seFloor)
        val text = String.format(Locale.US, "forward %.3f%% vs expected %.3f%% per trade over %d trades", actual, expectation.averagePct, n)
        return when {
            actual <= 0.0 -> ForwardComparison(ForwardState.DIVERGING, expectation.averagePct, actual, n, "$text: forward trading is not profitable")
            (expectation.averagePct - actual) / se > Z_LIMIT -> ForwardComparison(ForwardState.DIVERGING, expectation.averagePct, actual, n, "$text: significantly below expectation")
            else -> ForwardComparison(ForwardState.ON_TRACK, expectation.averagePct, actual, n, text)
        }
    }
}

/** The OPEN entry policy passes a regime refusal through in Live alike; STRICT blocks it. */
internal fun mustBlockLiveRegime(@Suppress("UNUSED_PARAMETER") live: Boolean, openPolicyBypassed: Boolean): Boolean =
    !openPolicyBypassed

/** Latest validation of each department pair, kept across restarts. */
object ValidationRegistry {
    const val MAX_AGE_MS = 3L * 86_400_000L
    private const val KEY = "validation_v1"
    private var reports: Map<String, ValidationReport> = emptyMap()
    private var store: ((String) -> Unit)? = null

    private fun key(dept: TradingDept, symbol: String) = "${dept.name}:$symbol"

    @Synchronized fun attach(saved: String?, save: (String) -> Unit) {
        store = save
        reports = saved?.let { decode(it) } ?: emptyMap()
    }

    @Synchronized fun record(r: ValidationReport) {
        // Only a sufficiently evidenced performance failure becomes a sticky rejection.
        // Thin samples and technical/data failures remain eligible for controlled Live evidence collection.
        if (r.evidenceClass == StrategyEvidenceClass.GENUINE_FAILURE) {
            val why = r.findings.firstOrNull { it.kind == FindingKind.PERFORMANCE_FAILURE }?.detail ?: r.reasons.first()
            RejectedRegistry.reject(RejectedRegistry.pairKey(r.dept, r.symbol), why, "${r.dept.label} validation", liveOnly = true, nowMs = r.atMs)
        }
        reports = reports + (key(r.dept, r.symbol) to r)
        store?.invoke(encode(reports.values))
    }

    @Synchronized fun get(dept: TradingDept, symbol: String): ValidationReport? = reports[key(dept, symbol)]

    @Synchronized fun newestMs(): Long = reports.values.maxOfOrNull { it.atMs } ?: 0L

    @Synchronized fun clear() { reports = emptyMap() }

    /**
     * Strategy status is not a pre-trade veto while evidence is UNPROVEN or PROMISING.
     * Current market-data, setup, session, exchange and execution gates remain mandatory elsewhere.
     * Only a measured strategy failure or a sufficiently sampled adverse Live forward result can suspend it.
     */
    fun refusal(trades: List<DeptTrade>, dept: TradingDept, symbol: String, nowMs: Long): String? {
        val r = get(dept, symbol) ?: return null // UNPROVEN: collect controlled Live evidence.
        if (r.performanceStatus == StrategyPerformanceStatus.FAILED) {
            return "strategy performance FAILED: ${r.reasons.firstOrNull() ?: "measured validation failure"}"
        }
        val forward = trades.filter { it.dept == dept && it.symbol == symbol && it.live && it.atMs >= r.atMs }
            .sortedBy { it.atMs }.takeLast(60)
        if (forward.size < ForwardCheck.MIN_TRADES) return null // Still UNPROVEN/PROMISING; gather Live observations.
        val check = ForwardCheck.compare(r.expectation, forward.map { it.netPct })
        return when (check.state) {
            ForwardState.PENDING, ForwardState.ON_TRACK -> null
            ForwardState.DIVERGING -> "Live forward evidence is diverging: ${check.message}"
        }
    }

    /** Market condition attribution never changes the independent strategy performance status. */
    fun regimeRefusal(@Suppress("UNUSED_PARAMETER") dept: TradingDept,
                      @Suppress("UNUSED_PARAMETER") symbol: String,
                      @Suppress("UNUSED_PARAMETER") regime: MarketRegime?): String? = null

    fun describe(trades: List<DeptTrade>, dept: TradingDept, symbol: String): String {
        val r = get(dept, symbol) ?: return "Validation: not run yet"
        val fwd = ForwardCheck.compare(r.expectation, trades.filter { it.dept == dept && it.live && it.symbol == symbol && it.atMs >= r.atMs }.sortedBy { it.atMs }.takeLast(60).map { it.netPct })
        val head = when (r.performanceStatus) {
            StrategyPerformanceStatus.UNPROVEN -> "Strategy performance: UNPROVEN (eligible to collect controlled Live evidence)"
            StrategyPerformanceStatus.PROMISING -> "Strategy performance: PROMISING"
            StrategyPerformanceStatus.VALIDATED -> "Strategy performance: VALIDATED"
            StrategyPerformanceStatus.FAILED -> "Strategy performance: FAILED (${r.reasons.firstOrNull() ?: "measured failure"})"
        }
        val marketAttribution = if (r.profitableRegimes.isEmpty()) "Market conditions: attribution not yet available"
            else "Profitable market conditions: ${r.profitableRegimes.map { it.name }.sorted().joinToString()}"
        return "$head • $marketAttribution • ${fwd.message}"
    }

    internal fun encode(list: Collection<ValidationReport>): String = JSONArray().also { a ->
        list.forEach { r ->
            a.put(JSONObject().put("dept", r.dept.name).put("symbol", r.symbol).put("at", r.atMs).put("passed", r.passed)
                .put("reasons", JSONArray(r.reasons)).put("f", Evidence.encode(r.findings))
                .put("profitableRegimes", JSONArray(r.profitableRegimes.map { it.name }))
                .put("regimes", JSONArray(r.profitableRegimes.map { it.name }))
                .put("lines", JSONArray(r.lines))
                .put("exp", r.expectation?.let { JSONObject().put("n", it.trades).put("avg", it.averagePct).put("win", it.winRatePct).put("sd", it.stdevPct) }))
        }
    }.toString()

    internal fun decode(text: String): Map<String, ValidationReport>? = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                fun strings(name: String) = o.getJSONArray(name).let { j -> (0 until j.length()).map { j.getString(it) } }
                val dept = TradingDept.valueOf(o.getString("dept"))
                val exp = o.optJSONObject("exp")?.let { Expectation(it.getInt("n"), it.getDouble("avg"), it.getDouble("win"), it.getDouble("sd")) }
                val regimeNames = if (o.has("profitableRegimes")) strings("profitableRegimes") else strings("regimes")
                ValidationReport(dept, o.getString("symbol"), o.getLong("at"), o.getBoolean("passed"), strings("reasons"),
                    regimeNames.map { MarketRegime.valueOf(it) }.toSet(), exp, strings("lines"), Evidence.decode(o.optJSONArray("f")))
            }.getOrNull()
        }.associateBy { key(it.dept, it.symbol) }
    }.getOrNull()
}
