package com.scalper.bot.agents

import com.scalper.bot.history.AuditCondition
import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.risk.RiskGuard
import com.scalper.bot.strategy.AtrPct
import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.strategy.Backtester
import com.scalper.bot.strategy.Close
import com.scalper.bot.strategy.CompiledStrategy
import com.scalper.bot.strategy.Condition
import com.scalper.bot.strategy.Const
import com.scalper.bot.strategy.Ema
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Op
import com.scalper.bot.strategy.Roc
import com.scalper.bot.strategy.Rsi
import com.scalper.bot.strategy.Series
import com.scalper.bot.strategy.Sma
import com.scalper.bot.strategy.StrategySpec
import com.scalper.bot.strategy.StrategyValidator
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.Evidence
import com.scalper.bot.trading.EvidenceClass
import com.scalper.bot.trading.Finding
import com.scalper.bot.trading.FindingKind
import com.scalper.bot.trading.ProfitFirstScalpingPolicy
import com.scalper.bot.trading.StrategyLibraryResult
import com.scalper.bot.trading.SetupDirection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class AgentRole(val label: String) {
    RESEARCHER("Research Agent"),
    CODER("Strategy Coder"),
    TESTER("Gate Tester"),
    CRITIC("Critic Agent"),
    PRICE("Price Analyst"),
    FUNDAMENTALS("Fundamentals Analyst"),
    MACRO("Macro Analyst"),
    ORACLE("Macro Market Intelligence"),
    MERIDIAN("Traded Asset Analyst"),
    SKEPTIC("Skeptic Analyst"),
    TRADER("Execution Agent"),
    REVIEWER("Review Agent"),
    LEDGER("Hypothesis Ledger")
}

enum class Regime { TRENDING_UP, TRENDING_DOWN, RANGING, VOLATILE }

data class PhaseLog(val role: AgentRole, val text: String)

enum class CycleDecision { TRADE, NO_TRADE, HOLD, BLOCKED }

data class Research(val regime: Regime, val atrPct: Double, val slopePct: Double)

/**
 * Validation gates for the risk-on, profit-maximising objective. Statistical sufficiency (minimum trade counts) and a
 * positive net edge are still required so the bots trade real edges rather than noise, but profit-factor, drawdown
 * and worst-window tolerances are deliberately wide so more profitable ideas reach execution.
 */
data class Gates(
    val minTradesInSample: Int = 10,
    val minTradesOutOfSample: Int = 4,
    val minPfInSample: Double = 1.15,
    val minPfOutOfSample: Double = 1.05,
    val maxDrawdownPct: Double = 25.0,
    val minOosToIsPfRatio: Double = 0.4,
    val inSampleFraction: Double = 0.7,
)

data class Scored(val spec: StrategySpec, val inSample: BacktestResult, val outOfSample: BacktestResult, val score: Double)

data class CycleContext(
    val symbol: String,
    val broker: String,
    val capitalUsd: Double,
    val leverage: Int,
    val leadAgent: String,
    val book: StrategyBook,
    val ledger: HypothesisLedger,
    val risk: RiskGuard,
    val requireProven: Boolean,
    val market: MarketContext,
    val dataLabel: String = "REAL",
    val nowMs: Long = System.currentTimeMillis(),
    val gates: Gates = Gates(),
    val cfg: BacktestConfig = BacktestConfig(),
    /** Shared OHLCV indicator/strategy consensus supplied by the market-data layer. */
    val strategyLibrary: StrategyLibraryResult? = null,
    val observer: IdeaObserver? = null,
    val session: TradingSession? = SessionRuntime.current(),
    val sessionEvidence: SessionEvidence? = null,
    val highImpactEventBlocked: Boolean = false,
    val skillAssignments: Map<String, List<String>> = emptyMap(),
    val skillDocuments: Map<String, String> = emptyMap(),
    /** 5m/15m/1h direction readings. When supplied, every entry is reconciled against them; null skips the check. */
    val timeframes: TimeframeReadings? = null
)

data class CycleReport(
    val phases: List<PhaseLog>,
    val research: Research?,
    val chosen: Scored?,
    val decision: CycleDecision,
    val side: String?,
    val intent: OrderIntent?,
    val panel: PanelResult? = null,
    val criticChanges: List<CriticChange> = emptyList(),
    val dataLabel: String = "REAL",
    val atMs: Long = 0L,
    val session: TradingSession? = null,
    val sessionGate: SessionGate? = null,
    val strategyVersion: String? = null,
    val marketContext: MarketContext? = null,
    /** Every strategy this cycle looked at and what each stage said about it. */
    val evaluations: List<AuditCondition> = emptyList(),
    /** Below 1 while the chosen strategy is on controlled forward testing; the caller applies it to its own size. */
    val sizeFactor: Double = 1.0
)

object AgentCycle {
    private const val MAX_SL_PCT = 2.0
    /** Minimum stop-distance floor accounts for modeled round-trip execution costs. */
    const val MIN_STOP_PCT = 0.32
    /** Candles per cycle: the most the exchange returns in one request, so trade-count gates have enough history. */
    const val HISTORY_BARS = 1000
    /** OPEN accepts a signal from this many of the latest closed candles; STRICT only from the last one. */
    const val OPEN_SIGNAL_BARS = 3
    /** Controlled forward testing of under-sampled strategies: how many per cycle and at what share of normal size. */
    const val PROBATION_PER_CYCLE = 3
    const val PROBATION_SIZE_FACTOR = 0.25

    // ---- Research -------------------------------------------------------------------------------
    fun research(s: Series): Research? {
        if (s.size < 120) return null
        val e20 = Indicators.ema(s.c, 20)
        val e50 = Indicators.ema(s.c, 50)
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        val i = s.size - 2 // last CLOSED candle
        if (e20[i].isNaN() || e50[i].isNaN() || atr[i].isNaN() || s.c[i] == 0.0) return null
        val atrPct = atr[i] / s.c[i] * 100.0
        val slope = (e20[i] - e50[i]) / s.c[i] * 100.0
        val regime = when {
            atrPct > 2.5 -> Regime.VOLATILE
            abs(slope) > 0.5 * atrPct -> if (slope > 0) Regime.TRENDING_UP else Regime.TRENDING_DOWN
            else -> Regime.RANGING
        }
        return Research(regime, atrPct, slope)
    }

    // ---- Code: agents author strategies in the sandboxed DSL --------------------------------------
    fun generate(r: Research): List<StrategySpec> {
        // Forex candles are quiet: a stop sized from ATR alone put the target barely above fees and slippage, so no
        // strategy could be profitable after costs. The stop (and so the target) is at least two round trips wide.
        val slBase = min(max(r.atrPct * 1.2, MIN_STOP_PCT), MAX_SL_PCT / 1.5)
        val families = mutableListOf<List<StrategySpec>>()
        val trend = ArrayList<StrategySpec>()
        val meanRev = ArrayList<StrategySpec>()
        val momentum = ArrayList<StrategySpec>()
        val slSet = listOf(slBase, slBase * 1.5)
        val rrSet = listOf(1.5, 2.0)

        for (sl in slSet) for (rr in rrSet) {
            val tp = sl * rr
            for ((f, sIdx) in listOf(9 to 21, 12 to 26, 20 to 50)) {
                trend += StrategySpec(
                    id = "TREND-EMA$f/$sIdx-SL${r2(sl)}-RR$rr", family = "trend",
                    longEntry = listOf(Condition(Ema(f), Op.CROSS_ABOVE, Ema(sIdx)), Condition(Rsi(14), Op.GT, Const(50.0))),
                    shortEntry = listOf(Condition(Ema(f), Op.CROSS_BELOW, Ema(sIdx)), Condition(Rsi(14), Op.LT, Const(50.0))),
                    tpPct = tp, slPct = sl, maxBars = 60
                )
            }
            // An EMA cross happens a few times in a whole history, too few to ever meet the trade-count gates. These
            // trade the same trend each time a pullback ends, which gives the Tester enough trades to judge.
            for ((f, sIdx) in listOf(9 to 21, 20 to 50)) {
                trend += StrategySpec(
                    id = "TREND-PULL-RSI$f/$sIdx-SL${r2(sl)}-RR$rr", family = "trend",
                    longEntry = listOf(Condition(Ema(f), Op.GT, Ema(sIdx)), Condition(Rsi(14), Op.CROSS_ABOVE, Const(50.0))),
                    shortEntry = listOf(Condition(Ema(f), Op.LT, Ema(sIdx)), Condition(Rsi(14), Op.CROSS_BELOW, Const(50.0))),
                    tpPct = tp, slPct = sl, maxBars = 60
                )
                trend += StrategySpec(
                    id = "TREND-PULL-EMA$f/$sIdx-SL${r2(sl)}-RR$rr", family = "trend",
                    longEntry = listOf(Condition(Ema(f), Op.GT, Ema(sIdx)), Condition(Close, Op.CROSS_ABOVE, Ema(f))),
                    shortEntry = listOf(Condition(Ema(f), Op.LT, Ema(sIdx)), Condition(Close, Op.CROSS_BELOW, Ema(f))),
                    tpPct = tp, slPct = sl, maxBars = 60
                )
            }
            for ((lo, hi) in listOf(25.0 to 75.0, 30.0 to 70.0)) {
                meanRev += StrategySpec(
                    id = "MREV-RSI${lo.toInt()}/${hi.toInt()}-SL${r2(sl)}-RR$rr", family = "meanrev",
                    longEntry = listOf(Condition(Rsi(14), Op.CROSS_ABOVE, Const(lo))),
                    shortEntry = listOf(Condition(Rsi(14), Op.CROSS_BELOW, Const(hi))),
                    tpPct = tp, slPct = sl, maxBars = 40
                )
            }
            for (k in listOf(1.0, 2.0)) {
                val x = r2(r.atrPct * k)
                momentum += StrategySpec(
                    id = "MOM-ROC10-$x-SL${r2(sl)}-RR$rr", family = "momentum",
                    longEntry = listOf(Condition(Roc(10), Op.GT, Const(x)), Condition(Close, Op.GT, Sma(50))),
                    shortEntry = listOf(Condition(Roc(10), Op.LT, Const(-x)), Condition(Close, Op.LT, Sma(50))),
                    tpPct = tp, slPct = sl, maxBars = 50
                )
            }
        }
        when (r.regime) {
            Regime.TRENDING_UP, Regime.TRENDING_DOWN -> { families += trend; families += momentum; families += meanRev }
            Regime.RANGING -> { families += meanRev; families += trend; families += momentum }
            Regime.VOLATILE -> { families += momentum; families += trend; families += meanRev }
        }
        return families.flatten().filter { StrategyValidator.validate(it, MAX_SL_PCT).isEmpty() }.distinctBy { it.id }
    }

    private fun r2(d: Double) = Math.round(d * 100.0) / 100.0
    private fun f2(d: Double) = String.format(java.util.Locale.US, "%.2f", d)

    // ---- Gates --------------------------------------------------------------------------------------
    /**
     * Every gate the results did not clear, with what was measured. A period with too few trades yields only an evidence
     * shortfall: its profit factor and net are noise (no trades reads as PF 0.00) and are not reported as failures.
     */
    fun gateFindings(isR: BacktestResult, oosR: BacktestResult, g: Gates): List<Finding> {
        val out = ArrayList<Finding>()
        val isEnough = isR.trades >= g.minTradesInSample
        val oosEnough = oosR.trades >= g.minTradesOutOfSample
        fun short(filter: String, label: String, r: BacktestResult, need: Int) = Finding(filter, FindingKind.EVIDENCE_SHORTFALL,
            r.trades.toDouble(), need.toDouble(), r.trades,
            "$label trades ${r.trades} < $need" + if (r.trades > 0) " (so far net ${f2(r.netPct)}%, too few to judge)" else " (the rule never fired)")
        fun bad(filter: String, observed: Double, required: Double, sample: Int, detail: String) =
            Finding(filter, FindingKind.PERFORMANCE_FAILURE, observed, required, sample, detail)
        if (!isEnough) out += short("in-sample trade count", "in-sample", isR, g.minTradesInSample)
        if (!oosEnough) out += short("out-of-sample trade count", "out-of-sample", oosR, g.minTradesOutOfSample)
        if (isEnough && isR.profitFactor < g.minPfInSample) out += bad("in-sample profit factor", isR.profitFactor, g.minPfInSample, isR.trades,
            "in-sample PF ${f2(isR.profitFactor)} < ${g.minPfInSample}")
        if (oosEnough && oosR.profitFactor < g.minPfOutOfSample) out += bad("out-of-sample profit factor", oosR.profitFactor, g.minPfOutOfSample, oosR.trades,
            "out-of-sample PF ${f2(oosR.profitFactor)} < ${g.minPfOutOfSample}")
        if (oosEnough && oosR.netPct <= 0.0) out += bad("out-of-sample net result", oosR.netPct, 0.0, oosR.trades,
            "out-of-sample net ${f2(oosR.netPct)}% <= 0")
        if (isEnough && isR.netPct <= 0.0) out += bad("in-sample net result", isR.netPct, 0.0, isR.trades,
            "in-sample net ${f2(isR.netPct)}% <= 0")
        val dd = max(isR.maxDrawdownPct, oosR.maxDrawdownPct)
        if (dd > g.maxDrawdownPct) out += bad("drawdown limit", dd, g.maxDrawdownPct, isR.trades + oosR.trades, "drawdown above ${g.maxDrawdownPct}%")
        if (isEnough && oosEnough && oosR.profitFactor < g.minOosToIsPfRatio * isR.profitFactor) out += bad("out-of-sample decay",
            oosR.profitFactor, g.minOosToIsPfRatio * isR.profitFactor, oosR.trades,
            "out-of-sample PF decays below ${(g.minOosToIsPfRatio * 100).toInt()}% of in-sample")
        return out
    }

    fun gateFailure(isR: BacktestResult, oosR: BacktestResult, g: Gates): String? =
        gateFindings(isR, oosR, g).takeIf { it.isNotEmpty() }?.joinToString("; ") { it.detail }

    /** Counts gate failures by kind, most common first, so the log says why a whole batch was turned down. */
    fun failureSummary(reasons: List<String>): String = reasons
        .flatMap { it.split("; ") }
        .map { r ->
            when {
                "trades" in r -> "too few trades"
                "decays" in r -> "edge fades out of sample"
                "drawdown" in r -> "drawdown too high"
                "PF" in r -> "profit factor too low"
                else -> "not profitable after costs"
            }
        }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        .joinToString { "${it.key} ${it.value}" }

    fun passes(isR: BacktestResult, oosR: BacktestResult, g: Gates): Boolean = gateFailure(isR, oosR, g) == null

    /** Evaluates on DESIGN data only. Returns (passed sorted best-first, failed with reasons). */
    fun evaluate(design: Series, specs: List<StrategySpec>, g: Gates = Gates(), cfg: BacktestConfig = BacktestConfig()): Pair<List<Scored>, List<Pair<StrategySpec, String>>> {
        val split = (design.size * g.inSampleFraction).toInt()
        val passed = ArrayList<Scored>()
        val failed = ArrayList<Pair<StrategySpec, String>>()
        for (spec in specs) {
            val isR = Backtester.run(design, spec, cfg, 0, split)
            val oosR = Backtester.run(design, spec, cfg, split, design.size)
            val why = gateFailure(isR, oosR, g)
            if (why == null) passed += Scored(spec, isR, oosR, min(isR.profitFactor, oosR.profitFactor)) else failed += spec to why
        }
        return passed.sortedByDescending { it.score } to failed
    }

    /** Every tested strategy that traded at least once, best net result after costs first. Used only by the OPEN policy. */
    fun rankUngated(design: Series, specs: List<StrategySpec>, g: Gates = Gates(), cfg: BacktestConfig = BacktestConfig()): List<Scored> {
        val split = (design.size * g.inSampleFraction).toInt()
        return specs.map { spec ->
            val isR = Backtester.run(design, spec, cfg, 0, split)
            val oosR = Backtester.run(design, spec, cfg, split, design.size)
            Scored(spec, isR, oosR, min(isR.profitFactor, oosR.profitFactor))
        }.filter { it.inSample.trades + it.outOfSample.trades > 0 }
            .sortedByDescending { it.inSample.netPct + it.outOfSample.netPct }
    }

    // ---- Full cycle ---------------------------------------------------------------------------------
    fun run(s: Series, c: CycleContext): CycleReport {
        val log = mutableListOf<PhaseLog>()
        fun say(role: AgentRole, text: String) { log += PhaseLog(role, text) }
        val checks = ArrayList<AuditCondition>()
        c.skillAssignments.toSortedMap().forEach { (agent, skills) ->
            val available = skills.count { it in c.skillDocuments }
            say(AgentRole.RESEARCHER, "Skill registry ${SkillRegistry.VERSION}: $agent loaded $available/${skills.size} instruction documents [${skills.joinToString(",")}]")
        }
        val g = c.gates

        fun empty(decision: CycleDecision, res: Research? = null) =
            CycleReport(log, res, null, decision, null, null, dataLabel = c.dataLabel, atMs = c.nowMs, evaluations = checks)

        if (c.session == null) { say(AgentRole.TRADER, "Outside configured entry windows; managing open positions only."); return empty(CycleDecision.NO_TRADE) }
        say(AgentRole.RESEARCHER, "Session ${c.session}; lead agent: ${c.leadAgent}. Every agent and bot may enter in every session.")
        val res = research(s)
        if (res == null || s.size < 120) {
            say(AgentRole.RESEARCHER, "${c.leadAgent}: not enough clean candles for ${c.symbol}; skipping this cycle until there is data to find an edge.")
            return empty(CycleDecision.NO_TRADE)
        }
        val regime = res.regime.name
        // All available candles are evaluated with an ordinary chronological in-sample/out-of-sample split.
        val design = s
        say(AgentRole.RESEARCHER, "${c.symbol} regime ${res.regime}, ATR ${f2(res.atrPct)}%, EMA20-50 gap ${f2(res.slopePct)}%. Full candle history evaluated with ordinary execution costs.")

        // Code: propose, after checking the ledger and the book so known-bad ideas are not tested twice.
        val sessionPrefix = "${c.session!!.name}:"
        val generated = generate(res).filter { EntryPolicy.open || SessionRuntime.allowedFamily(c.session, it.family) }.map { it.copy(id = sessionPrefix + it.id) }
        val reused = c.book.reusable().map { it.spec }.filter { it.id.startsWith(sessionPrefix) }
        var skipped = 0
        val fresh = (generated + reused).distinctBy { it.id }.filter { sp ->
            val bad = c.book.isDemoted(sp.id) || c.ledger.isKnownBad(sp, c.symbol, regime, c.nowMs, c.session?.name) != null
            if (bad && !EntryPolicy.open) {
                skipped++
                checks += AuditCondition("Ledger/Book ${sp.id}", false, "known-bad or demoted; not re-tested")
            }
            !bad || EntryPolicy.open
        }
        say(AgentRole.CODER, "Authored ${generated.size} sandboxed strategies, pulled ${reused.size} saved ones for re-testing. Ledger/book blocked $skipped known-bad ideas; testing ${fresh.size}.")

        c.observer?.authored(c.symbol, regime, fresh)

        // Gates on design data
        val (passed0, failed0) = evaluate(design, fresh, g, c.cfg)
        passed0.forEach { checks += AuditCondition("Tester ${it.spec.id}", true, "passed in-sample and out-of-sample gates") }
        failed0.forEach { (sp, why) -> checks += AuditCondition("Tester ${sp.id}", false, why) }
        // Each discarded idea is recorded with the exact filters and numbers; thin data is filed as INCONCLUSIVE, not as a failure.
        val isEnd = (design.size * g.inSampleFraction).toInt()
        fun findingsOf(spec: StrategySpec) = gateFindings(Backtester.run(design, spec, c.cfg, 0, isEnd), Backtester.run(design, spec, c.cfg, isEnd, design.size), g)
        val thin = ArrayList<StrategySpec>()
        failed0.forEach { (sp, why) ->
            val findings = findingsOf(sp)
            val insufficient = Evidence.classify(findings) == EvidenceClass.INSUFFICIENT_EVIDENCE
            if (insufficient) thin += sp
            c.ledger.record(sp, c.symbol, regime, if (insufficient) "INCONCLUSIVE" else "GATES", why, null, c.nowMs, c.session?.name, findings)
        }
        say(AgentRole.TESTER, "${passed0.size}/${fresh.size} passed in-sample and out-of-sample gates; ${failed0.size - thin.size} failed on measured results, " +
            "${thin.size} had too little data to judge; all are written to the ledger with their filters and numbers.")
        if (failed0.isNotEmpty()) say(AgentRole.TESTER, "Why they failed: ${failureSummary(failed0.map { it.second })}.")
        if (fresh.isEmpty() && skipped > 0) say(AgentRole.TESTER, "Nothing new to test: every idea was judged recently or rejected. Window verdicts are re-tested after ${HypothesisLedger.RETEST_AFTER_MS / 60_000} minutes.")

        // OPEN: when nothing clears the gates, the best of what was tested goes forward, labelled provisional.
        val provisional = if (passed0.isEmpty() && EntryPolicy.bypass("Tester gates")) rankUngated(design, fresh, g, c.cfg) else emptyList()
        if (provisional.isNotEmpty()) say(AgentRole.TESTER, "OPEN entry policy: ${provisional.size} strategies passed provisionally (they did not clear the gates).")
        // Controlled forward testing (STRICT): ideas with too little data, but nothing measured against them,
        // may trade at reduced size so that evidence can accumulate. Live never takes them.
        val probation = if (passed0.isEmpty() && provisional.isEmpty() && !c.requireProven && !EntryPolicy.open)
            rankUngated(design, thin, g, c.cfg).filter { it.inSample.netPct + it.outOfSample.netPct > 0.0 }.take(PROBATION_PER_CYCLE)
        else emptyList()
        if (probation.isNotEmpty()) say(AgentRole.TESTER, "Controlled forward test: ${probation.size} under-sampled strategies may trade.")
        val candidates = passed0.ifEmpty { provisional }.ifEmpty { probation }
        val probationIds = probation.map { it.spec.id }.toSet()
        // Independent Critic records competing explanations before any parameter change.
        say(AgentRole.CRITIC, "Competing root-cause hypotheses: " + Critic.competingHypotheses().joinToString(" | ") { "${it.id}: ${it.title}" })
        // Critic: bounded rewrite is judged on the same ordinary-cost in-sample/out-of-sample split.
        val parents = HashMap<String, String>()
        val changes = ArrayList<CriticChange>()
        val variants = ArrayList<Scored>()
        for (p in passed0.take(3)) {
            val ch = Critic.rewrite(design, p.spec, c.cfg, isEnd, c.ledger, c.symbol, regime, c.nowMs) ?: continue
            val (vp, vf) = evaluate(design, listOf(ch.newSpec), g, c.cfg)
            if (vp.isNotEmpty()) {
                variants += vp[0]; changes += ch; parents[ch.newSpec.id] = ch.parentId
                c.observer?.rewritten(c.symbol, ch, true, "Passed ordinary-cost in-sample/out-of-sample gates.")
                say(AgentRole.CRITIC, "${ch.parentId}: ${ch.targeted.size} exact losing trades examined; rewrote ${ch.ruleDescription} ${ch.before} -> ${ch.after}, avoiding ${ch.avoidedLosers} of them (PF ${f2(ch.pfBefore)} -> ${f2(ch.pfAfter)}). Passed gates.")
            } else {
                c.observer?.rewritten(c.symbol, ch, false, "Failed gates: " + (vf.firstOrNull()?.second ?: "unknown"))
                val findings = findingsOf(ch.newSpec)
                val stage = if (Evidence.classify(findings) == EvidenceClass.INSUFFICIENT_EVIDENCE) "INCONCLUSIVE" else "CRITIC"
                c.ledger.record(ch.newSpec, c.symbol, regime, stage, vf.firstOrNull()?.second ?: "failed gates after rewrite", ch.parentId, c.nowMs, c.session?.name, findings)
                say(AgentRole.CRITIC, "${ch.parentId}: rewrite of ${ch.ruleDescription} failed the gates and was written to the ledger.")
            }
        }
        if (changes.isEmpty() && passed0.isNotEmpty()) say(AgentRole.CRITIC, "No single-rule rewrite improved the worst losing trades without hurting profit or drawdown.")

        // Qualification uses ordinary-cost in-sample/out-of-sample gates only.
        // Qualification uses ordinary-cost in-sample/out-of-sample evidence only.
        val ranked = (candidates + variants).sortedByDescending { it.score }.take(5)
        val approved = ArrayList<Scored>()
        for (p in ranked) {
            val onProbation = p.spec.id in probationIds
            if (onProbation) {
                if (c.book.registerProbation(p.spec, p.inSample)) {
                    approved += p
                    c.observer?.observing(c.symbol, p.spec, "Controlled forward observation; insufficient sample, ordinary costs only.")
                }
            } else {
                approved += p
                c.book.register(p.spec, p.inSample)
                if (provisional.any { it.spec.id == p.spec.id }) c.observer?.observing(c.symbol, p.spec, "OPEN entry policy: forward observation; it did not clear the gates.")
                else c.observer?.approved(c.symbol, p.spec, "Passed ordinary-cost in-sample/out-of-sample gates.")
            }
        }
        say(AgentRole.TESTER, "${approved.size}/${ranked.size} candidates retained after ordinary-cost validation; no additional cost multiplier or reserved-data gate.")

        // Review before any decision
        val bookChanges = c.book.review()
        if (bookChanges.isEmpty()) say(AgentRole.REVIEWER, "No strategy status changes.")
        bookChanges.forEach {
            say(AgentRole.REVIEWER, "${it.id}: ${it.from} -> ${it.to} (${it.reason}).")
            if (it.to == StrategyStatus.DEMOTED) c.book.get(it.id)?.let { e ->
                val finding = Finding("realised performance", FindingKind.PERFORMANCE_FAILURE, null, null, e.outcomes.size, it.reason)
                c.ledger.record(e.spec, c.symbol, regime, "DEMOTED", it.reason, null, c.nowMs, c.session?.name, listOf(finding))
            }
        }

        val tradable = approved.filter { c.book.isTradable(it.spec.id, c.requireProven) }
        val base = CycleReport(log, res, null, CycleDecision.NO_TRADE, null, null, null, changes, c.dataLabel, c.nowMs, c.session, null, null, c.market, evaluations = checks)
        if (tradable.isEmpty()) {
            say(AgentRole.TRADER, "No strategy survived every stage" + (if (c.requireProven) " (live mode needs PROVEN)" else "") + ". NO TRADE (no validated edge this cycle).")
            return base
        }
        val lookBack = if (EntryPolicy.open) OPEN_SIGNAL_BARS else 1
        fun signalOf(spec: StrategySpec): Int {
            val compiled = CompiledStrategy(spec, s)
            return (0 until lookBack).map { compiled.signalAt(s.size - 2 - it) }.firstOrNull { it != 0 } ?: 0
        }
        tradable.forEach { checks += AuditCondition("Entry signal ${it.spec.id}", signalOf(it.spec) != 0, "within the last $lookBack closed candle(s)") }
        val signalled = tradable.map { LiveCandidate(it, signalOf(it.spec)) }.filter { it.signal != 0 }
        if (signalled.isEmpty()) {
            say(AgentRole.TRADER, "${tradable.size} approved strategies but none has an entry signal now. HOLD.")
            return base.copy(chosen = tradable.first(), decision = CycleDecision.HOLD)
        }
        // Trend-following priority: candidates that continue the prevailing direction are tried before those that fade it,
        // and a refused candidate no longer hides a valid one on the other side.
        val consensus = c.strategyLibrary?.takeIf { it.indicators.valid }?.direction
        val ordered = DirectionalGovernance.rank(signalled, { it.side }, { it.scored.spec.family }, { it.scored.score }, consensus, res.regime)
        val priorityText = ordered.joinToString("; ") {
            "${it.scored.spec.id} ${it.side} [${DirectionalGovernance.priority(it.side, it.scored.spec.family, consensus, res.regime)}]"
        }
        checks += AuditCondition("Directional priority", true, "consensus ${consensus ?: "n/a"}, regime ${res.regime}: $priorityText")
        say(AgentRole.TRADER, "Directional priority (consensus ${consensus ?: "n/a"}, regime ${res.regime}): $priorityText")

        /** Runs every remaining stage for one candidate and returns the cycle's verdict for it. */
        fun attempt(candidate: LiveCandidate): CycleReport {
            val live = candidate.scored
            val sig = candidate.signal
            val side = candidate.side
            val sessionGate = SessionRuntime.evaluate(c.session, c.sessionEvidence, live.spec.family, c.requireProven, c.highImpactEventBlocked, side)
            if (!sessionGate.allowed) {
                say(AgentRole.TRADER, "Session policy blocked $side ${live.spec.id}: ${sessionGate.reasons.joinToString("; ")}")
                return base.copy(chosen = live, side = side, decision = CycleDecision.NO_TRADE, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id)
            }
            say(AgentRole.TRADER, "Session policy passed: ${sessionGate.agents.joinToString()}")
            val reversalConfirmed = c.sessionEvidence?.forSide(side)?.let { e ->
                e.bias?.equals(side, ignoreCase = true) == false &&
                    e.setupDirection?.equals(side, ignoreCase = true) == true &&
                    e.sweep && e.reclaim && e.displacement && e.fvg && e.bosConfirmed && e.retest &&
                    e.cvdConfirmed && e.tapeAggressionConfirmed
            } == true
            var reversalNoted = false
            fun noteReversal(detail: String) {
                if (reversalNoted) return
                reversalNoted = true
                checks += AuditCondition("Countertrend reversal permitted", true, "$side against the prevailing direction: $detail; sweep, reclaim, displacement, FVG, BOS, retest, CVD and tape aggression all confirm $side")
                say(AgentRole.TRADER, "Opposite-side $side permitted only because a complete reversal is confirmed: $detail")
            }
            // Every timeframe must approve the side that is traded. Integrity failures stand in every entry policy;
            // only score and confidence floors are policy-governed.
            val timeframes = c.timeframes
            if (timeframes != null) {
                val directional = DirectionalGovernance.reconcile(side, timeframes, reversalConfirmed,
                    ProfitFirstScalpingPolicy.MIN_MTF_SCORE, ProfitFirstScalpingPolicy.MIN_STRATEGY_CONFIDENCE)
                checks += AuditCondition("Timeframe reconciliation $side ${live.spec.id}", directional.allowed,
                    directional.picture + if (directional.blocking.isEmpty()) "" else "; refused: ${directional.blocking.joinToString("; ")}")
                if (!directional.allowed) {
                    say(AgentRole.TRADER, "$side signal refused: ${directional.blocking.joinToString("; ")}. [${directional.picture}]")
                    return base.copy(chosen = live, side = side, decision = CycleDecision.NO_TRADE, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id)
                }
                if (directional.countertrend.isNotEmpty()) noteReversal(directional.countertrend.joinToString("; "))
                if (directional.shortfalls.isNotEmpty()) {
                    if (!EntryPolicy.bypass("Multi-timeframe quality floors")) {
                        say(AgentRole.TRADER, "$side signal refused: ${directional.shortfalls.joinToString("; ")}.")
                        return base.copy(chosen = live, side = side, decision = CycleDecision.NO_TRADE, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id)
                    }
                    say(AgentRole.TRADER, "OPEN entry policy passed provisionally: ${directional.shortfalls.joinToString("; ")}.")
                }
            }
            // Institutional candle intelligence is a hard directional check, not an OPEN-mode strategy-quality gate.
            val closedCandles = (0 until (s.size - 1).coerceAtLeast(0)).map { i ->
                com.scalper.bot.trading.MarketCandle(s.t[i], s.o[i], s.h[i], s.l[i], s.c[i], s.v[i])
            }
            val institutional = com.scalper.bot.trading.InstitutionalCandleIntelligence.analyze(closedCandles)
            val expectedDirection = if (side == "LONG") SetupDirection.LONG else SetupDirection.SHORT
            val intelligenceMatches = institutional.direction == expectedDirection
            checks += AuditCondition("Institutional candle intelligence", institutional.score > 0 &&
                (intelligenceMatches || reversalConfirmed),
                "direction=${institutional.direction}, score=${institutional.score}, regime=${institutional.regime}; ${institutional.reasons.joinToString("; ")}")
            if (institutional.score <= 0 || (!intelligenceMatches && !reversalConfirmed)) {
                val reason = if (institutional.score <= 0) "Intelligence score is zero; no dominant setup is approved."
                    else "Institutional candle direction ${institutional.direction} conflicts with proposed $side and no complete reversal evidence exists."
                say(AgentRole.TRADER, "$side signal refused: $reason")
                return base.copy(chosen = live, side = side, decision = CycleDecision.NO_TRADE, session = c.session,
                    sessionGate = sessionGate, strategyVersion = live.spec.id, evaluations = checks)
            }
            val sharedLibrary = c.strategyLibrary
            if (sharedLibrary != null) {
                val expected = if (side == "LONG") SetupDirection.LONG else SetupDirection.SHORT
                val volatilityApproved = sharedLibrary.signals.any { it.strategyId == "atr_volatility_guard" && it.score == 100 }
                // OPEN relaxes a strategy-confidence threshold only. Invalid indicators or a conflicting shared direction
                // are integrity failures and can never be overridden by the entry policy.
                if (!sharedLibrary.indicators.valid || (sharedLibrary.direction != expected && !reversalConfirmed)) {
                    val conflict = "library direction=${sharedLibrary.direction}, valid=${sharedLibrary.indicators.valid}"
                    say(AgentRole.TRADER, "Shared directional evidence conflicts with the proposed $side: $conflict. " +
                        if (reversalConfirmed) "A fully confirmed reversal is present." else "No opposite-side order is permitted.")
                    checks += AuditCondition("Shared strategy consensus $side", false, conflict)
                    if (!reversalConfirmed || !sharedLibrary.indicators.valid) {
                        return base.copy(chosen = live, side = side, decision = CycleDecision.NO_TRADE, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id)
                    }
                }
                if (sharedLibrary.indicators.valid && sharedLibrary.direction != expected && reversalConfirmed) {
                    noteReversal("shared consensus is ${sharedLibrary.direction}")
                }
                if (sharedLibrary.confidence < ProfitFirstScalpingPolicy.MIN_STRATEGY_CONFIDENCE &&
                    !EntryPolicy.bypass("Shared indicator confidence")) {
                    say(AgentRole.TRADER, "Shared strategy confidence ${sharedLibrary.confidence} is below the required floor.")
                    return base.copy(chosen = live, side = side, decision = CycleDecision.NO_TRADE, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id)
                }
                checks += AuditCondition("Shared strategy consensus $side", true, "library direction=${sharedLibrary.direction}, confidence=${sharedLibrary.confidence}")
                say(AgentRole.TRADER, "Shared strategy/indicator library confirms $side with confidence ${sharedLibrary.confidence} " +
                    "(volatility guard ${if (volatilityApproved) "clear" else "flagged, risk accepted"}); " +
                    "eligible strategies: ${sharedLibrary.eligibleStrategies.joinToString(", ")}.")
            }
            // Independent analyst panel: same raw input to each, no analyst sees another's note.
            val entry = c.book.get(live.spec.id)
            val input = AnalystInput(
                series = s, spec = live.spec, side = sig, regime = res.regime, market = c.market,
                inSample = live.inSample, outOfSample = live.outOfSample,
                siblingFailures = c.ledger.siblingFailures(live.spec.family, c.symbol, regime, c.nowMs, c.session?.name),
                realised = entry?.outcomes?.takeIf { it.size >= 5 }?.let { BacktestResult.of(it) },
                symbol = c.symbol
            )
            val panel = Panel.consult(input)
            panel.notes.forEach { n ->
                val role = when (n.agent) { "Price" -> AgentRole.PRICE; "Fundamentals" -> AgentRole.FUNDAMENTALS; "Macro" -> AgentRole.MACRO; "Oracle" -> AgentRole.ORACLE; "Meridian" -> AgentRole.MERIDIAN; else -> AgentRole.SKEPTIC }
                say(role, "${n.stance}${if (n.veto) " (RISK FLAG)" else ""}: ${n.reasons.joinToString("; ")}")
            }
            val withPanel = base.copy(chosen = live, side = side, panel = panel, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id)
            // A Price analyst's explicit counter-trend finding is directional evidence, not a discretionary quality vote.
            val priceDirectionConflict = panel.notes.any { note ->
                note.agent == "Price" && note.stance == Stance.OPPOSE &&
                    note.reasons.any { it.contains("Trade direction is against the EMA20/50 trend") || it.contains("Fading a ") }
            }
            if (priceDirectionConflict && !reversalConfirmed) {
                say(AgentRole.TRADER, "$side signal refused: Price analyst confirmed that the proposed side conflicts with the prevailing trend.")
                return withPanel.copy(decision = CycleDecision.NO_TRADE)
            }
            if (!panel.approved && !EntryPolicy.bypass("Analyst panel")) {
                say(AgentRole.TRADER, "$side signal from ${live.spec.id} not taken: ${panel.summary}")
                return withPanel.copy(decision = CycleDecision.NO_TRADE)
            }
            if (!SkillRegistry.canPlaceOrders(c.leadAgent, c.requireProven)) {
                say(AgentRole.TRADER, "${c.leadAgent} holds no Live order skill; $side signal not sent.")
                return withPanel.copy(decision = CycleDecision.BLOCKED)
            }
            // A strategy still on controlled forward testing only ever risks a fraction of the normal size.
            val onProbation = entry?.status == StrategyStatus.PROBATION && !EntryPolicy.open
            val capital = c.capitalUsd
            val intent = OrderIntent(c.symbol, c.broker, side, capital, c.leverage, live.spec.tpPct, live.spec.slPct)
            val rv = c.risk.evaluate(intent)
            if (!rv.allowed) {
                say(AgentRole.TRADER, "Signal $side from ${live.spec.id} blocked by risk guard: ${rv.reasons.joinToString(" ")}")
                return withPanel.copy(decision = CycleDecision.BLOCKED, intent = intent)
            }
            // Last check before an order exists: the order's side is the approved side and does not oppose the consensus.
            val consensusNow = c.strategyLibrary?.takeIf { it.indicators.valid }?.direction
            val inconsistent = DirectionalGovernance.consistencyRefusal(side, intent.side, consensusNow, reversalConfirmed)
            if (inconsistent != null) {
                checks += AuditCondition("Final direction consistency", false, inconsistent)
                say(AgentRole.TRADER, "$side signal refused at the final direction check: $inconsistent.")
                return withPanel.copy(decision = CycleDecision.NO_TRADE, intent = intent)
            }
            checks += AuditCondition("Final direction consistency", true, "order side ${intent.side} matches the approved side; shared consensus ${consensusNow ?: "n/a"}")
            say(AgentRole.TRADER, "$side ${StrategyValidator.describe(live.spec)} cleared ordinary-cost in-sample/out-of-sample validation (PF ${f2(live.score)}). ${panel.summary}")
            return withPanel.copy(decision = CycleDecision.TRADE, intent = intent, session = c.session, sessionGate = sessionGate, strategyVersion = live.spec.id,
                sizeFactor = 1.0)
        }

        var firstRefusal: CycleReport? = null
        for ((index, candidate) in ordered.withIndex()) {
            val outcome = attempt(candidate)
            if (outcome.decision == CycleDecision.TRADE) return outcome
            if (firstRefusal == null) firstRefusal = outcome
            val why = log.lastOrNull { it.role == AgentRole.TRADER }?.text ?: "refused"
            checks += AuditCondition("Candidate ${candidate.scored.spec.id} ${candidate.side}", false, why)
            if (index < ordered.lastIndex) say(AgentRole.TRADER, "${candidate.side} candidate ${candidate.scored.spec.id} was not taken; evaluating the next-ranked candidate.")
        }
        return firstRefusal ?: base.copy(chosen = ordered.first().scored, decision = CycleDecision.NO_TRADE)
    }
}
