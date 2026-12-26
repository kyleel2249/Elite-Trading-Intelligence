package com.scalper.bot.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.lab.LabDepth
import com.scalper.bot.lab.LabReport
import com.scalper.bot.lab.LabVerdict
import com.scalper.bot.lab.StrategyLab
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary

/** Cumulative net result of one backtest, trade by trade. The number under it carries the meaning; colour only reinforces it. */
@Composable
private fun LabEquityCurve(pcts: List<Double>) {
    if (pcts.size < 2) return
    val points = pcts.runningFold(0.0) { a, b -> a + b }
    val low = points.minOrNull() ?: 0.0
    val span = ((points.maxOrNull() ?: 0.0) - low).takeIf { it > 0.0 } ?: 1.0
    val color = if (points.last() >= 0.0) BullCyan else BearRed
    Canvas(Modifier.fillMaxWidth().height(56.dp)) {
        val step = size.width / (points.size - 1)
        for (i in 1 until points.size) {
            drawLine(
                color,
                Offset((i - 1) * step, size.height - ((points[i - 1] - low) / span).toFloat() * size.height),
                Offset(i * step, size.height - ((points[i] - low) / span).toFloat() * size.height), strokeWidth = 3f
            )
        }
    }
}

/**
 * Manual backtesting and forward testing. Backtest replays every strategy on past candles with real costs and judges it on
 * out-of-sample, walk-forward, Monte Carlo, cost-stress and parameter-robustness evidence; forward testing then follows the winners
 * on new candles only, and a strategy whose forward results keep up with its backtest is ESTABLISHED. Nothing here places an order.
 */
@Composable
fun StrategyLabCard() {
    val clipboard = LocalClipboardManager.current
    var filter by remember { mutableStateOf<LabVerdict?>(null) }
    var openKey by remember { mutableStateOf<String?>(null) }
    val results = StrategyLab.results
    val shown = results.filter { filter == null || it.assessment.verdict == filter }.take(40)
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Backtesting and forward testing", color = TextPrimary, fontSize = 14.sp)
            Text(
                "Backtest replays every strategy on past candles with real costs and judges it on unseen data, walk-forward stretches, " +
                    "Monte Carlo, 1.5x/2x cost stress and sensitivity to its own stop and target settings. Forward testing then follows the winners " +
                    "on new candles only. No orders are placed.",
                color = TextSecondary, fontSize = 10.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LabDepth.values().forEach { d ->
                    val on = StrategyLab.depth == d
                    OutlinedButton(onClick = { if (!StrategyLab.running) StrategyLab.depth = d }) {
                        Text((if (on) "● " else "") + d.label, fontSize = 10.sp, color = if (on) BullCyan else TextSecondary)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (StrategyLab.running) Button(onClick = { StrategyLab.cancel() }) { Text("Cancel backtest") }
                else Button(onClick = { StrategyLab.runBacktest() }) { Text("Run backtest") }
                OutlinedButton(onClick = { StrategyLab.startForward(false) }, enabled = results.isNotEmpty()) { Text("Forward-test winners", fontSize = 11.sp) }
                OutlinedButton(onClick = { StrategyLab.startForward(true) }, enabled = results.isNotEmpty()) { Text("+ promising & insufficient", fontSize = 11.sp) }
            }
            Text("Automatic backtesting and forward testing are disabled. Use the manual actions above when you explicitly want to run research.", color = TextSecondary, fontSize = 10.sp)
            if (StrategyLab.running) LinearProgressIndicator(progress = { StrategyLab.progress }, modifier = Modifier.fillMaxWidth())
            Text(StrategyLab.status, color = TextSecondary, fontSize = 10.sp)

            if (StrategyLab.markets.isNotEmpty()) {
                Text("Market evaluation", color = TextPrimary, fontSize = 12.sp)
                StrategyLab.markets.forEach { Text(LabReport.marketLine(it), color = TextSecondary, fontSize = 9.sp) }
            }

            if (results.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { filter = null }) { Text((if (filter == null) "● " else "") + "All ${results.size}", fontSize = 10.sp) }
                    LabVerdict.values().forEach { v ->
                        TextButton(onClick = { filter = v }) {
                            Text((if (filter == v) "● " else "") + "${v.label.take(6)} ${results.count { it.assessment.verdict == v }}", fontSize = 10.sp)
                        }
                    }
                }
                shown.forEach { r ->
                    val color = when (r.assessment.verdict) {
                        LabVerdict.PROFITABLE -> BullCyan
                        LabVerdict.REJECTED -> BearRed
                        else -> TextSecondary
                    }
                    Column(Modifier.fillMaxWidth().clickable { openKey = if (openKey == r.target.key) null else r.target.key }) {
                        Text("${r.assessment.verdict.label}  ${r.target.label} ${r.target.symbol} ${r.target.interval}", color = color, fontSize = 11.sp)
                        Text(LabReport.headline(r), color = TextSecondary, fontSize = 9.sp)
                        if (openKey == r.target.key) {
                            LabEquityCurve(r.trades.map { it.netPct })
                            LabReport.detail(r).forEach { Text(it, color = TextSecondary, fontSize = 9.sp) }
                            TextButton(onClick = { clipboard.setText(AnnotatedString(LabReport.tradesCsv(r))) }) { Text("Copy this strategy's trades (CSV)", fontSize = 10.sp) }
                        }
                    }
                }
                if (results.count { filter == null || it.assessment.verdict == filter } > shown.size)
                    Text("Showing the first ${shown.size}. Copy the report for every result.", color = TextSecondary, fontSize = 9.sp)
            }

            Text("Forward tests (${StrategyLab.forward.size}, ${StrategyLab.forward.count { it.established }} established)", color = TextPrimary, fontSize = 12.sp)
            if (StrategyLab.forwardStatus.isNotEmpty()) Text(StrategyLab.forwardStatus, color = TextSecondary, fontSize = 10.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Automatic forward refresh is disabled.", color = TextSecondary, fontSize = 10.sp)
                TextButton(onClick = { StrategyLab.refreshForward() }) { Text("Refresh manually", fontSize = 10.sp) }
            }
            StrategyLab.forward.forEach { v ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(LabReport.forwardLine(v), color = if (v.established) BullCyan else TextSecondary, fontSize = 9.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { StrategyLab.stopForward(v.entry.target.key) }) { Text("Stop", fontSize = 10.sp) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(StrategyLab.reportLines().joinToString("\n"))) }) { Text("Copy full report", fontSize = 11.sp) }
                if (StrategyLab.forward.isNotEmpty()) OutlinedButton(onClick = { StrategyLab.clearForward() }) { Text("Stop all forward tests", fontSize = 11.sp) }
            }
        }
    }
}
