package com.scalper.bot.desk

import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import com.scalper.bot.strategy.TradeRecord
import com.scalper.bot.desk.intel.Resampler
import com.scalper.bot.trading.ProfitLockExit
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Everything a trade costs in the lab. Funding is charged per 8-hour boundary the position stays open. Latency is modelled as
 * extra adverse slippage: the average absolute bar move scaled by the square root of (latency / bar length), a random-walk
 * approximation. All of these are assumptions to stress strategies with, not measured exchange data.
 */
data class CostModel(
    val feePctPerSide: Double = 0.06,
    val slippagePct: Double = 0.02,
    val fundingPctPer8h: Double = 0.0,
    /** false: funding costs both sides (conservative). true: positive funding is paid by longs and received by shorts. */
    val signedFunding: Boolean = false,
    val latencyMs: Long = 0L,
    val warmupBars: Int = 60
) {
    companion object {
        fun of(cfg: BacktestConfig) = CostModel(cfg.feePctPerSide, cfg.slippagePct, warmupBars = cfg.warmupBars)
        const val FUNDING_MS = 8 * 3_600_000L
    }
}

/**
 * Same conventions as the app's Backtester: next-bar-open entry, costs both sides, and the live exit model
 * ([ProfitLockExit]): a structural stop-loss, a profit-lock trailing stop, take-profit, time limit or simulated liquidation.
 */
object DeskBacktester {
    fun run(
        s: Series,
        signal: (Int) -> Int,
        p: StyleParams,
        cfg: BacktestConfig = BacktestConfig(),
        from: Int = 0,
        to: Int = s.size,
        costs: CostModel = CostModel.of(cfg)
    ): BacktestResult {
        val end = minOf(to, s.size)
        var i = max(from, costs.warmupBars)
        val pcts = ArrayList<Double>()
        val records = ArrayList<TradeRecord>()
        val slip = costs.slippagePct / 100.0
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        var latency = 0.0
        if (costs.latencyMs > 0L && end > 2) {
            var moves = 0.0
            for (k in 1 until end) moves += Math.abs(s.c[k] / s.c[k - 1] - 1.0)
            val bar = Resampler.barMs(s).toDouble()
            latency = sqrt(minOf(costs.latencyMs / bar, 1.0)) * (moves / (end - 1))
        }
        while (i < end - 1) {
            val sig = signal(i)
            if (sig == 0) {
                i++
                continue
            }
            val entryIdx = i + 1
            val entry = s.o[entryIdx] * (1 + sig * (slip + latency))
            val trade = ProfitLockExit.Trade(sig, entry, entry * p.slPct / 100.0, entry * (1 + sig * p.tpPct / 100.0), cfg.leverage, levels = com.scalper.bot.trading.TakeProfitLadder.DEFAULT_LEVELS)
            var exit = Double.NaN
            var reason = "END"
            var j = entryIdx
            var bars = 0
            while (j < end) {
                bars++
                val hit = trade.check(s.o[j], s.h[j], s.l[j])
                if (hit != null) { exit = hit.price; reason = hit.reason; break }
                if (bars >= p.maxBars && sig * (s.c[j] / entry - 1.0) * 100.0 > com.scalper.bot.trading.TakeProfitLadder.ROUND_TRIP_PCT) { exit = s.c[j]; reason = ProfitLockExit.REASON_TIME; break }
                trade.advance(s.c[j], atr[j])
                j++
            }
            if (exit.isNaN()) {
                exit = s.c[end - 1]
                j = end - 1
            }
            val exitAdj = exit * (1 - sig * slip)
            var pct = trade.grossPct(exit, slip) - 2 * costs.feePctPerSide
            if (costs.fundingPctPer8h != 0.0) {
                val crossings = Math.floorDiv(s.t[j], CostModel.FUNDING_MS) - Math.floorDiv(s.t[entryIdx], CostModel.FUNDING_MS)
                pct -= crossings * costs.fundingPctPer8h * (if (costs.signedFunding) sig else 1)
            }
            pcts += pct
            records += TradeRecord(entryIdx, j, sig, pct, reason)
            i = j + 1
        }
        return BacktestResult.of(pcts, records)
    }
}

data class LabConfig(
    val candidates: Int = 48,
    /** Fraction of history used to design (search) parameters. */
    val designEnd: Double = 0.6,
    /** End of the validation slice used to choose between finalists; the rest is the sealed test, looked at once. */
    val validationEnd: Double = 0.8,
    val minBars: Int = 400,
    val minDesignTrades: Int = 20,
    val finalists: Int = 3,
    val minSealedTrades: Int = 8,
    val minSealedPf: Double = 1.15,
    /** The sealed profit factor must keep at least this share of the design profit factor, or the edge is treated as overfit. */
    val minRetention: Double = 0.5,
    /**
     * Multiple-testing guard. Trying more variants makes a lucky winner more likely, so the sealed profit factor an agent must
     * reach rises by this much per natural-log unit of the total variants it (and its past research rounds) has tried.
     */
    val deflationPerLogVariant: Double = 0.03,
    val regimeMinDesignTrades: Int = 10,
    val regimeMinSealedTrades: Int = 5,
    val regimeCandidates: Int = 40,
    val ensembleCandidates: Int = 32,
    /** Size stops and targets from the measured volatility (see [DeskCalibration]). */
    val volatilityScaled: Boolean = true,
    /** Costs applied to every design, validation and sealed run. */
    val costs: CostModel = CostModel()
) {
    /** Sealed profit factor required after [trials] variants have been tried in total. */
    fun requiredSealedPf(trials: Int): Double = minSealedPf + deflationPerLogVariant * ln(max(1, trials).toDouble())
}

data class ResearchResult(
    val agentId: String,
    val style: AgentStyle,
    val tried: Int,
    val qualified: Int,
    val chosen: StyleParams?,
    val design: BacktestResult?,
    val validation: BacktestResult?,
    val sealed: BacktestResult?,
    val promoted: Boolean,
    val verdict: String,
    /** The sealed profit factor that had to be beaten once the multiple-testing guard was applied. */
    val requiredPf: Double = 0.0,
    /** Variants tried by this agent in total, including earlier rounds. */
    val trials: Int = 0,
    val partnerParams: StyleParams? = null,
    val regime: MarketRegime? = null
)

/**
 * Independent research for one agent: it searches only its own parameter space with its own seeded random stream.
 * Selection never sees the sealed slice; only the single chosen finalist is tested on it, so a promotion is an honest
 * out-of-sample result (still a backtest: promotion leads to probation, not to live trading).
 * Three guards sit on top of the split: the multiple-testing bar ([LabConfig.requiredSealedPf]), optional confirmation on the
 * sealed slice of other symbols, and the retention check against the design result.
 */
object AgentLab {
    private class Draw(val params: StyleParams, val partnerParams: StyleParams?)

    /** Volatility is read from the design slice only, so the validation and sealed data stay unseen. */
    private fun rangeFor(style: AgentStyle, s: Series, cfg: LabConfig): ParamRange =
        if (!cfg.volatilityScaled) style.range else DeskCalibration.range(
            style, DeskCalibration.atrPct(s, (s.size * cfg.designEnd).toInt()), 2 * (cfg.costs.feePctPerSide + cfg.costs.slippagePct)
        )

    fun research(
        agentId: String, style: AgentStyle, s: Series, seed: Long, cfg: LabConfig = LabConfig(),
        priorTrials: Int = 0, confirm: List<Series> = emptyList()
    ): ResearchResult {
        val range = rangeFor(style, s, cfg)
        return pipeline(
            agentId, style, null, null, s, seed, cfg, cfg.candidates, priorTrials, confirm,
            cfg.minDesignTrades, cfg.minSealedTrades, sampler = { Draw(range.sample(it), null) },
            build = { ser, d -> StyleSignals.build(style, ser, d.params) }
        )
    }

    /** An ensemble: [style] signals that count only when [partner] has agreed in the same direction within the last few bars. */
    fun researchEnsemble(
        agentId: String, style: AgentStyle, partner: AgentStyle, s: Series, seed: Long, cfg: LabConfig = LabConfig(),
        priorTrials: Int = 0, confirm: List<Series> = emptyList()
    ): ResearchResult {
        val range = rangeFor(style, s, cfg)
        val partnerRange = rangeFor(partner, s, cfg)
        return pipeline(
            agentId, style, partner, null, s, seed, cfg, cfg.ensembleCandidates, priorTrials, confirm,
            cfg.minDesignTrades, cfg.minSealedTrades,
            sampler = { Draw(range.sample(it), partnerRange.sample(it)) },
            build = { ser, d -> AgentSignals.build(style, partner, ser, d.params, d.partnerParams) }
        )
    }

    /** Tunes parameters for one market regime only: the signal is silenced on every bar that is not in [regime]. */
    fun researchRegime(
        agentId: String, style: AgentStyle, partner: AgentStyle?, partnerParams: StyleParams?, regime: MarketRegime,
        s: Series, seed: Long, cfg: LabConfig = LabConfig(), priorTrials: Int = 0, confirm: List<Series> = emptyList()
    ): ResearchResult {
        val masks = java.util.IdentityHashMap<Series, Array<MarketRegime>>()
        fun mask(ser: Series) = masks.getOrPut(ser) { RegimeMask.compute(ser) }
        val range = rangeFor(style, s, cfg)
        return pipeline(
            agentId, style, partner, partnerParams, s, seed xor regime.ordinal.toLong() * 7919L, cfg, cfg.regimeCandidates, priorTrials, confirm,
            cfg.regimeMinDesignTrades, cfg.regimeMinSealedTrades,
            sampler = { Draw(range.sample(it), partnerParams) },
            build = { ser, d ->
                val base = AgentSignals.build(style, partner, ser, d.params, d.partnerParams)
                val m = mask(ser)
                val f: (Int) -> Int = { i -> if (i < m.size && m[i] == regime) base(i) else 0 }
                f
            },
            regime = regime
        )
    }

    private fun pipeline(
        agentId: String, style: AgentStyle, partner: AgentStyle?, fixedPartnerParams: StyleParams?, s: Series, seed: Long, cfg: LabConfig,
        candidates: Int, priorTrials: Int, confirm: List<Series>, minDesignTrades: Int, minSealedTrades: Int,
        sampler: (java.util.Random) -> Draw, build: (Series, Draw) -> (Int) -> Int, regime: MarketRegime? = null
    ): ResearchResult {
        val n = s.size
        val trials = priorTrials + candidates
        val required = cfg.requiredSealedPf(trials)
        fun fail(tried: Int, qualified: Int, verdict: String, design: BacktestResult? = null, validation: BacktestResult? = null, sealed: BacktestResult? = null) =
            ResearchResult(agentId, style, tried, qualified, null, design, validation, sealed, false, verdict, required, trials, null, regime)
        if (n < cfg.minBars) return fail(0, 0, "Not enough history: needs ${cfg.minBars} candles, have $n")
        val designEnd = (n * cfg.designEnd).toInt()
        val validationEnd = (n * cfg.validationEnd).toInt()
        val random = java.util.Random(seed xor agentId.hashCode().toLong())
        val qualified = ArrayList<Candidate>()
        repeat(candidates) {
            val draw = sampler(random)
            val signal = build(s, draw)
            val design = DeskBacktester.run(s, signal, draw.params, from = 0, to = designEnd, costs = cfg.costs)
            if (design.trades >= minDesignTrades && design.profitFactor > 1.0 && design.netPct > 0.0) {
                val validation = DeskBacktester.run(s, signal, draw.params, from = designEnd, to = validationEnd, costs = cfg.costs)
                qualified += Candidate(draw, design, validation)
            }
        }
        if (qualified.isEmpty()) return fail(candidates, 0, "None of $candidates variants had a positive design edge with enough trades")
        val best = qualified.sortedByDescending { it.design.profitFactor }.take(cfg.finalists)
            .filter { it.validation.trades >= minSealedTrades / 2 && it.validation.profitFactor > 1.0 }
            .maxByOrNull { minOf(it.design.profitFactor, it.validation.profitFactor) }
            ?: return fail(candidates, qualified.size, "${qualified.size} variants showed a design edge but none held up on validation data")

        val sealed = DeskBacktester.run(s, build(s, best.draw), best.draw.params, from = validationEnd, to = n, costs = cfg.costs)
        val retention = if (best.design.profitFactor > 0.0) sealed.profitFactor / best.design.profitFactor else 0.0
        val passedSealed = sealed.trades >= minSealedTrades && sealed.profitFactor >= required &&
            retention >= cfg.minRetention && sealed.netPct > 0.0
        var confirmNote = ""
        var passedConfirm = true
        if (passedSealed && confirm.isNotEmpty()) {
            var testable = 0
            var failed = 0
            for (other in confirm) {
                if (other.size < cfg.minBars) continue
                val from = (other.size * cfg.validationEnd).toInt()
                val r = DeskBacktester.run(other, build(other, best.draw), best.draw.params, from = from, to = other.size, costs = cfg.costs)
                if (r.trades >= 4) {
                    testable++
                    if (r.profitFactor < 1.0 && r.netPct < 0.0) failed++
                }
            }
            if (testable > 0) {
                passedConfirm = failed * 2 <= testable
                confirmNote = " Other symbols: $failed of $testable lost money."
            }
        }
        val promoted = passedSealed && passedConfirm
        val where = if (regime != null) " in ${regime.name.lowercase()} markets" else ""
        val verdict = when {
            promoted -> "Promoted to probation$where: sealed test PF ${f(sealed.profitFactor)} over ${sealed.trades} trades (design PF ${f(best.design.profitFactor)}, bar PF ${f(required)} after $trials variants).$confirmNote"
            passedSealed -> "Rejected$where on cross-symbol confirmation.$confirmNote"
            else -> "Rejected$where on the sealed test: PF ${f(sealed.profitFactor)} over ${sealed.trades} trades (design PF ${f(best.design.profitFactor)}, needs PF >= ${f(required)} after $trials variants, $minSealedTrades+ trades and ${f(cfg.minRetention * 100.0)}% retention)"
        }
        return ResearchResult(
            agentId, style, candidates, qualified.size, if (promoted) best.draw.params else null, best.design, best.validation, sealed,
            promoted, verdict, required, trials, if (promoted) (best.draw.partnerParams ?: fixedPartnerParams) else null, regime
        )
    }

    private class Candidate(val draw: Draw, val design: BacktestResult, val validation: BacktestResult)

    private fun f(d: Double) = String.format(Locale.US, "%.2f", d)
}

/** Regime of every bar, using only the data up to that bar (the same view the live desk has). */
object RegimeMask {
    fun compute(s: Series): Array<MarketRegime> = Array(s.size) { i -> RegimeDetector.detect(s, i + 1).regime }
}
