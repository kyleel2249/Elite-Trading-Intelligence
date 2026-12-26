package com.scalper.bot.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.desk.AgentPerformance
import com.scalper.bot.desk.AgentStatus
import com.scalper.bot.desk.Consensus
import com.scalper.bot.desk.DeskRuntime
import com.scalper.bot.desk.DeskScan
import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal val Amber = Color(0xFFF0B90B)
internal val Blue = Color(0xFF3861FB)

internal fun regimeColor(r: MarketRegime): Color = when (r) {
    MarketRegime.TRENDING -> BullCyan
    MarketRegime.RANGING -> Blue
    MarketRegime.VOLATILE -> Amber
    MarketRegime.LOW_LIQUIDITY -> BearRed
    MarketRegime.UNKNOWN -> TextSecondary
}

internal fun statusColor(s: AgentStatus): Color = when (s) {
    AgentStatus.ACTIVE -> BullCyan
    AgentStatus.PROBATION -> Amber
    AgentStatus.SUSPENDED -> BearRed
    AgentStatus.UNPROVEN -> TextSecondary
}

internal fun consensusText(c: Consensus): String = when {
    c.voters == 0 -> "no active voters"
    c.direction > 0 -> String.format(Locale.US, "LONG %.0f%% (%d)", c.agreement * 100.0, c.voters)
    c.direction < 0 -> String.format(Locale.US, "SHORT %.0f%% (%d)", c.agreement * 100.0, c.voters)
    else -> String.format(Locale.US, "no consensus (%d)", c.voters)
}

internal fun perfText(p: AgentPerformance): String {
    if (p.trades == 0) return "no verified trades yet"
    val pf = p.profitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
    return String.format(Locale.US, "%d tr | WR %.0f%% | PF %s | net %+.2f%%", p.trades, p.winRatePct, pf, p.netPct)
}

internal fun clock(ms: Long): String {
    if (ms <= 0L) return "--:--"
    val f = SimpleDateFormat("HH:mm", Locale.US)
    f.timeZone = TimeZone.getTimeZone("UTC")
    return f.format(Date(ms))
}

@Composable
internal fun DeskChip(text: String, color: Color, onClick: (() -> Unit)? = null) {
    Surface(
        color = SurfacePill,
        shape = RoundedCornerShape(5.dp),
        modifier = if (onClick != null) Modifier.clickable { onClick() } else Modifier
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
    }
}

/** Beats while the desk has completed a pass recently; amber when its data is stale. */
@Composable
private fun DeskPulse(fresh: Boolean) {
    val pulse = rememberInfiniteTransition(label = "deskPulse")
    val a by pulse.animateFloat(
        initialValue = if (fresh) 0.3f else 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Reverse),
        label = "deskPulseAlpha"
    )
    Box(Modifier.size(8.dp).alpha(a).background(if (fresh) BullCyan else Amber, CircleShape))
}

@Composable
private fun ScanRow(scan: DeskScan) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(scan.symbol, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            DeskChip(scan.regime.regime.name.replace('_', ' '), regimeColor(scan.regime.regime))
            Text(consensusText(scan.overall), color = if (scan.overall.direction > 0) BullCyan else if (scan.overall.direction < 0) BearRed else TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(scan.regime.reason, color = TextSecondary, fontSize = 10.sp)
    }
}

/** Home-screen panel for the trading desk: regimes, department results, agent standings, and the agent lifecycle log. */
@Composable
fun TradingDeskSection() {
    val v = DeskRuntime.view
    var expanded by remember { mutableStateOf(false) }
    val fresh = v.updatedMs > 0L && System.currentTimeMillis() - v.updatedMs < 5 * 60_000L

    Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("TRADING DESK", color = Amber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    DeskPulse(fresh)
                }
                DeskChip("Re-run research", BullCyan) { DeskRuntime.requestResearch() }
            }
            Text(
                v.status + if (v.updatedMs > 0L) " | updated ${clock(v.updatedMs)} UTC" else "",
                color = TextSecondary, fontSize = 10.sp
            )

            if (v.scans.isEmpty()) {
                Text("Waiting for the first regime reading.", color = TextSecondary, fontSize = 11.sp)
            } else {
                v.scans.forEach { ScanRow(it) }
            }

            Text("DEPARTMENTS", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            v.departments.forEach { d ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(d.department.label, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text("${d.active} active | ${d.suspended} suspended | ${d.agents} agents", color = TextSecondary, fontSize = 10.sp)
                    }
                    Text(
                        if (d.verifiedTrades == 0) "no verified trades yet" else String.format(
                            Locale.US, "%d tr | WR %.0f%% | PF %s | net %+.2f%%", d.verifiedTrades, d.winRatePct,
                            d.profitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "-", d.netPct
                        ),
                        color = if (d.netPct >= 0.0) BullCyan else BearRed, fontSize = 10.sp
                    )
                }
            }

            Text("AGENTS", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            val rows = if (expanded) v.board else v.board.take(5)
            rows.forEach { r ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(r.rank?.let { "#$it" } ?: "-", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                        Text(r.agent.style.label, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        DeskChip(r.agent.status.name, statusColor(r.agent.status))
                    }
                    Text(perfText(r.performance), color = TextSecondary, fontSize = 10.sp)
                    if (expanded) {
                        val inv = v.investigations[r.agent.id]
                        if (r.agent.status == AgentStatus.SUSPENDED && inv != null) {
                            Text("Why: ${inv.hypothesis}. Next: ${inv.recommendation}", color = BearRed, fontSize = 10.sp)
                        } else {
                            Text(r.agent.note, color = TextSecondary, fontSize = 9.sp)
                        }
                    }
                }
            }

            if (expanded) {
                Text("ACTIVITY", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                if (v.events.isEmpty()) {
                    Text("No promotions, activations or suspensions yet.", color = TextSecondary, fontSize = 10.sp)
                }
                v.events.forEach { e ->
                    val c = when (e.kind) {
                        "SUSPENDED" -> BearRed
                        "PROMOTED", "REQUALIFIED", "ACTIVATED" -> BullCyan
                        else -> TextSecondary
                    }
                    Text("${clock(e.atMs)}  ${e.kind}  ${e.agentId}: ${e.detail}", color = c, fontSize = 10.sp)
                }
                Text("${v.openTrades} open forward trade(s)", color = TextSecondary, fontSize = 10.sp)
            }

            DeskChip(if (expanded) "Show less" else "Show all agents and activity", TextPrimary) { expanded = !expanded }
            Text(
                "Agents forward forward trade on live Bitget 5m candles; only those results are ranked. The desk places no orders and its consensus is advisory.",
                color = TextSecondary, fontSize = 9.sp
            )
        }
    }
}
