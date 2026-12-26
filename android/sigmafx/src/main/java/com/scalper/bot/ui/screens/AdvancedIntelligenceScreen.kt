package com.scalper.bot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.AdvancedIntelligenceEngines
import com.scalper.bot.trading.IntelligenceRefreshWorker
import java.util.Locale

@Composable
fun AdvancedIntelligenceScreen() {
    val s = AdvancedIntelligenceEngines.snapshot
    val feed = IntelligenceRefreshWorker.status
    LazyColumn(
        Modifier.fillMaxSize().background(Color(0xFF080B10)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("INSTITUTIONAL INTELLIGENCE", color = Color.White, fontSize = 18.sp)
            Text("${feed.symbol} • ${feed.exchange} • ${feed.state}", color = when (feed.state) {
                "LIVE" -> Color(0xFF56D69A)
                "ERROR", "NO DATA" -> Color(0xFFFFB36B)
                else -> Color(0xFF63D7E6)
            })
            Text("Pair source: Trade tab selection; scanner-ranked pair is used until a pair is selected.", color = Color.LightGray, fontSize = 11.sp)
            Text(feed.message, color = Color.LightGray, fontSize = 12.sp)
            Text("Refresh interval: 30 seconds • Candles: ${feed.candles} • Peer feeds: ${feed.peers}", color = Color.LightGray, fontSize = 11.sp)
            Text("Last attempt: ${IntelligenceRefreshWorker.formatTimestamp(feed.lastAttemptAt)}", color = Color.LightGray, fontSize = 11.sp)
            Text("Last successful feed: ${IntelligenceRefreshWorker.formatTimestamp(feed.lastSuccessAt)}", color = Color.LightGray, fontSize = 11.sp)
            Button(onClick = { IntelligenceRefreshWorker.refreshNow() }, enabled = feed.state != "FETCHING") {
                Text(if (feed.state == "FETCHING") "REFRESHING…" else "REFRESH INTELLIGENCE")
            }
            if (s.updatedAt > 0L) Text(
                "Analysis snapshot: ${IntelligenceRefreshWorker.formatTimestamp(s.updatedAt)}",
                color = Color.LightGray, fontSize = 11.sp
            )
        }
        item {
            IntelligencePanel("LIQUIDITY INTELLIGENCE", listOf(
                "Nearest pool: " + (s.liquidity?.nearestPool ?: "Insufficient candle history"),
                "Buy-side: " + (s.liquidity?.buySideLiquidity?.toString() ?: "—"),
                "Sell-side: " + (s.liquidity?.sellSideLiquidity?.toString() ?: "—"),
                "Sweep: " + (s.liquidity?.sweepDetected?.toString() ?: "—"),
                "Confidence: " + (s.liquidity?.confidence?.toString() ?: "—")
            ))
        }
        item {
            val trend = s.trend
            IntelligencePanel("MULTI-FACTOR TREND ANALYSIS", listOf(
                "State: " + (trend?.state?.name ?: "WAITING FOR DATA"),
                "Direction: " + (trend?.direction?.name ?: "NEUTRAL"),
                "Trend strength: " + (trend?.strength?.toString() ?: "—") + "/100",
                "Evidence confidence: " + (trend?.confidence?.toString() ?: "—") + "/100",
                "Continuation score (heuristic): " + (trend?.continuationScore?.toString() ?: "—") + "/100",
                "Reversal-risk score (heuristic): " + (trend?.reversalRiskScore?.toString() ?: "—") + "/100",
                "ATR: " + (trend?.atrPercent?.let { String.format(Locale.US, "%.3f%%", it) } ?: "—"),
                "EMA 20 / 50: " + (trend?.emaFast?.let { String.format(Locale.US, "%.6f", it) } ?: "—") +
                    " / " + (trend?.emaSlow?.let { String.format(Locale.US, "%.6f", it) } ?: "—")
            ) + (trend?.reasons ?: listOf("Trend evidence is not yet available.")) +
                (trend?.warnings ?: emptyList()) +
                listOf("Scores are heuristic decision-support metrics, not calibrated probabilities or standalone trade instructions."))
        }
        item {
            IntelligencePanel("ADAPTIVE MARKET REGIME", listOf(
                "Regime: " + (s.regime?.regime ?: "Insufficient candle history"),
                "Volatility: " + (s.regime?.volatilityPct?.let { String.format(Locale.US, "%.3f%%", it) } ?: "—"),
                "Trend efficiency: " + (s.regime?.trendEfficiency?.let { String.format(Locale.US, "%.3f", it) } ?: "—"),
                "Confidence: " + (s.regime?.confidence?.toString() ?: "—")
            ))
        }
        item {
            IntelligencePanel("CORRELATION & LEAD-LAG", if (s.correlations.isEmpty())
                listOf("No timestamp-aligned peer relationship could be calculated from the latest feeds.")
            else s.correlations.map {
                it.symbol + " • r=" + String.format(Locale.US, "%+.3f", it.correlation) +
                    " • lag=" + it.leadLagBars + " bars • n=" + it.samples
            })
        }
        item {
            IntelligencePanel("SMART EXECUTION OPTIMIZER", listOf(
                "Method: " + (s.execution?.method ?: "Waiting for order-book snapshot"),
                "Imbalance: " + (s.execution?.bookImbalancePct?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "—"),
                "Spread: " + (s.execution?.spreadBps?.let { String.format(Locale.US, "%.2f", it) } ?: "—") + " bps",
                "Depth: " + (s.execution?.depthUsd?.let { String.format(Locale.US, "%.2f", it) } ?: "—") + " USDT",
                "Quality: " + (s.execution?.quality?.toString() ?: "—") + "/100",
                s.execution?.warning ?: "Execution metrics are read-only; order routing is unchanged."
            ))
        }
        item {
            IntelligencePanel("PORTFOLIO-WIDE RISK", listOf(
                "Open confirmed positions: " + (s.portfolio?.activePositions?.toString() ?: "—"),
                "Gross notional: " + (s.portfolio?.grossNotionalUsd?.let { String.format(Locale.US, "%.2f", it) } ?: "—") + " USDT",
                "Largest symbol share: " + (s.portfolio?.largestSymbolSharePct?.let { String.format(Locale.US, "%.2f%%", it) } ?: "—"),
                "Directional notional: " + (s.portfolio?.directionalNotionalUsd?.let { String.format(Locale.US, "%+.2f", it) } ?: "—") + " USDT"
            ) + (s.portfolio?.warnings ?: emptyList()))
        }
        item {
            IntelligencePanel("STRATEGY LEARNING & VALIDATION", listOf(
                "Walk-forward signal samples: " + (s.validation?.samples?.toString() ?: "0"),
                "Status: " + (s.validation?.status ?: "Waiting for historical candle feed"),
                "Out-of-sample win rate: " + (s.validation?.winRatePct?.let { String.format(Locale.US, "%.2f%%", it) } ?: "—"),
                "Expectancy: " + (s.validation?.expectancyPct?.let { String.format(Locale.US, "%+.4f%%", it) } ?: "—"),
                "Profit factor: " + (s.validation?.profitFactor?.let { if (it.isFinite()) String.format(Locale.US, "%.3f", it) else "∞" } ?: "—"),
                "Max drawdown: " + (s.validation?.maxDrawdownPct?.let { String.format(Locale.US, "%.4f%%", it) } ?: "—"),
                "Historical candle-signal proxy, not realised trade PnL. No automatic strategy tuning."
            ))
        }
        if (s.dataWarnings.isNotEmpty()) item { IntelligencePanel("DATA QUALITY", s.dataWarnings) }
    }
}

@Composable
private fun IntelligencePanel(title: String, lines: List<String>) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF151B24)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, color = Color(0xFF63D7E6), fontSize = 12.sp)
        lines.forEach { Text(it, color = Color.White, fontSize = 12.sp) }
    }
}
