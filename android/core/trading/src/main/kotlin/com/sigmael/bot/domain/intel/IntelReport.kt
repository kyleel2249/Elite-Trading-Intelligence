package com.sigmael.bot.domain.intel

import java.util.Locale

data class IntelSection(val title: String, val lines: List<String>)

/** The Intel page's panels as plain text, shared by the screen and the Share button. */
object IntelReport {
    private fun f(pattern: String, value: Double?) = value?.let { String.format(Locale.US, pattern, it) } ?: "—"

    fun sections(s: IntelligenceSnapshot): List<IntelSection> = buildList {
        add(IntelSection("LIQUIDITY INTELLIGENCE", s.liquidity?.let {
            listOf(
                "Nearest pool: ${it.nearestPool}",
                "Buy-side: ${it.buySideLiquidity ?: "—"}",
                "Sell-side: ${it.sellSideLiquidity ?: "—"}",
                "Sweep: ${if (it.sweepDetected) "yes" else "no"}",
                "Confidence: ${it.confidence}"
            ) + it.notes
        } ?: listOf("Insufficient candle history")))
        val t = s.trend
        add(IntelSection("MULTI-FACTOR TREND ANALYSIS", listOf(
            "State: ${t.state.name}",
            "Direction: ${t.direction.name}",
            "Trend strength: ${t.strength}/100",
            "Evidence confidence: ${t.confidence}/100",
            "Continuation score (heuristic): ${t.continuationScore}/100",
            "Reversal-risk score (heuristic): ${t.reversalRiskScore}/100",
            "ATR: " + f("%.3f%%", t.atrPercent),
            "EMA 20 / 50: " + f("%.5f", t.emaFast) + " / " + f("%.5f", t.emaSlow)
        ) + t.reasons + t.warnings + "Scores are heuristic decision support, not probabilities or trade instructions."))
        val m = s.multiTimeframe
        add(IntelSection("MULTI-TIMEFRAME ALIGNMENT • 4H / 1H / 15M", listOf(
            "Alignment: ${m.direction.name} • ${m.state.name} • ${m.strength}/100"
        ) + listOf("4H", "1H", "15M").zip(m.timeframes).map { (tf, r) -> "$tf: ${r.direction.name} • ${r.state.name} • ${r.strength}/100" } + m.warnings))
        add(IntelSection("ADAPTIVE MARKET REGIME", s.regime?.let {
            listOf("Regime: ${it.regime}", "Volatility: " + f("%.3f%%", it.volatilityPct), "Trend efficiency: " + f("%.3f", it.trendEfficiency), "Confidence: ${it.confidence}")
        } ?: listOf("Insufficient candle history")))
        add(IntelSection("CORRELATION & LEAD-LAG", s.correlations.map {
            "${it.symbol} • r=" + f("%+.3f", it.correlation) + " • lag=${it.leadLagBars} bars • n=${it.samples}"
        }.ifEmpty { listOf("No timestamp-aligned peer relationship could be calculated.") }))
        val e = s.execution
        add(IntelSection("SMART EXECUTION OPTIMIZER", listOf(
            "Method: ${e.method}",
            "Imbalance: " + f("%+.2f%%", e.bookImbalancePct),
            "Spread: " + f("%.2f", e.spreadBps) + " bps",
            "Depth: " + f("%.2f", e.depthUsd) + " USDT",
            "Quality: ${e.quality}/100",
            e.warning ?: "Execution metrics are read-only; order routing is unchanged."
        )))
        add(IntelSection("PORTFOLIO-WIDE RISK", s.portfolio?.let {
            listOf(
                "Open positions: ${it.activePositions}",
                "Gross notional: " + f("%.2f", it.grossNotionalUsd) + " USDT",
                "Largest symbol share: " + f("%.2f%%", it.largestSymbolSharePct),
                "Directional notional: " + f("%+.2f", it.directionalNotionalUsd) + " USDT"
            ) + it.warnings
        } ?: listOf("Save Bitget keys on this phone to include your open positions.")))
        val v = s.validation
        add(IntelSection("STRATEGY LEARNING & VALIDATION", listOf(
            "Walk-forward signal samples: ${v.samples}",
            "Status: ${v.status}",
            "Out-of-sample win rate: " + f("%.2f%%", v.winRatePct),
            "Expectancy: " + f("%+.4f%%", v.expectancyPct),
            "Profit factor: " + (v.profitFactor?.let { if (it.isFinite()) String.format(Locale.US, "%.3f", it) else "∞" } ?: "—"),
            "Max drawdown: " + f("%.4f%%", v.maxDrawdownPct),
            "Historical candle-signal proxy, not realised trade PnL. No automatic strategy tuning."
        )))
        if (s.dataWarnings.isNotEmpty()) add(IntelSection("DATA QUALITY", s.dataWarnings))
    }

    fun text(s: IntelligenceSnapshot): String =
        "SIGMAEL INTEL • ${s.symbol} • ${s.candles} closed 5m candles\n\n" +
            sections(s).joinToString("\n\n") { it.title + "\n" + it.lines.joinToString("\n") }
}
