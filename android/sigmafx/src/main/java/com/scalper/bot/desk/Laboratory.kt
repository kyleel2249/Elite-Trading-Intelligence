package com.scalper.bot.desk

import com.scalper.bot.desk.intel.IntelCache
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.strategy.Series
import kotlin.math.max

data class RegimeStats(val regime: MarketRegime, val trades: Int, val winRatePct: Double, val profitFactor: Double, val netPct: Double)

data class ScenarioResult(val name: String, val costs: CostModel, val result: BacktestResult)

/**
 * One strategy's complete laboratory record. [research] is the usual design / validation / sealed test. [scenarios] re-runs the
 * promoted parameters on the sealed slice under harsher costs. [byRegime] splits the sealed trades by the regime at entry.
 * Parameters of a rejected strategy are not kept, so it has a sealed regime split but no stress scenarios.
 */
data class StrategyReport(
    val style: AgentStyle,
    val research: ResearchResult,
    val scenarios: List<ScenarioResult>,
    val byRegime: List<RegimeStats>,
    val survivesStress: Boolean,
    val summary: String
)

/** Strategy Research Laboratory: every strategy is researched on its own seeded search and judged on its own evidence. */
object StrategyLaboratory {
    const val STRESS_FUNDING_PCT_PER_8H = 0.01
    const val STRESS_LATENCY_MS = 1500L

    fun scenarios(base: CostModel): List<Pair<String, CostModel>> {
        val funded = base.copy(fundingPctPer8h = max(base.fundingPctPer8h, STRESS_FUNDING_PCT_PER_8H), signedFunding = false)
        val slow = base.copy(latencyMs = max(base.latencyMs, STRESS_LATENCY_MS))
        // Stress execution quality without reintroducing the retired 2x-fee assumption.
        val stressedSlippage = max(base.slippagePct * 1.5, base.slippagePct + 0.01)
        return listOf(
            "Base costs" to base,
            "Funding ${STRESS_FUNDING_PCT_PER_8H}% per 8h" to funded,
            "Latency ${STRESS_LATENCY_MS} ms" to slow,
            "Combined stress" to base.copy(
                fundingPctPer8h = funded.fundingPctPer8h,
                signedFunding = false,
                latencyMs = slow.latencyMs,
                slippagePct = stressedSlippage
            )
        )
    }

    fun byRegime(s: Series, result: BacktestResult): List<RegimeStats> {
        val regimes = IntelCache.of(s).regime
        val groups = HashMap<MarketRegime, MutableList<Double>>()
        for (r in result.records) {
            val at = regimes[(r.entryIdx - 1).coerceIn(0, regimes.size - 1)]
            groups.getOrPut(at) { ArrayList() } += r.pct
        }
        return MarketRegime.values().filter { groups.containsKey(it) }.map { regime ->
            val b = BacktestResult.of(groups[regime]!!)
            RegimeStats(regime, b.trades, b.winRate * 100.0, b.profitFactor, b.netPct)
        }
    }

    fun test(agentId: String, style: AgentStyle, s: Series, seed: Long, cfg: LabConfig = LabConfig()): StrategyReport {
        val research = AgentLab.research(agentId, style, s, seed, cfg)
        val sealed = research.sealed
        val regimes = if (sealed != null) byRegime(s, sealed) else emptyList()
        val params = research.chosen
        if (!research.promoted || params == null) {
            return StrategyReport(style, research, emptyList(), regimes, false, research.verdict)
        }
        val start = (s.size * cfg.validationEnd).toInt()
        val signal = StyleSignals.build(style, s, params)
        val runs = scenarios(cfg.costs).map { (name, costs) ->
            ScenarioResult(name, costs, DeskBacktester.run(s, signal, params, from = start, to = s.size, costs = costs))
        }
        val stress = runs.last().result
        val survives = stress.trades > 0 && stress.netPct > 0.0 && stress.profitFactor >= 1.0
        val summary = research.verdict + (if (survives) ". Survives combined stress (PF ${f(stress.profitFactor)})"
            else ". Fails combined stress (PF ${f(stress.profitFactor)}, net ${f(stress.netPct)}%)")
        return StrategyReport(style, research, runs, regimes, survives, summary)
    }

    fun testAll(s: Series, seed: Long, cfg: LabConfig = LabConfig(), styles: List<AgentStyle> = AgentStyle.values().toList()): List<StrategyReport> =
        styles.map { test("lab_${it.name.lowercase()}", it, s, seed, cfg) }

    private fun f(d: Double) = String.format(java.util.Locale.US, "%.2f", d)
}
