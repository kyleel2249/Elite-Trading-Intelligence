package com.scalper.bot.ui.screens

import com.scalper.bot.accounting.JournalLine
import com.scalper.bot.accounting.JournalTotals
import com.scalper.bot.accounting.LiveAccounting
import java.time.ZoneId
import com.scalper.bot.history.ExportRange
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.AppGraph
import com.scalper.bot.agents.AgentRole
import com.scalper.bot.agents.Critic
import com.scalper.bot.agents.CriticDesk
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.engine.AlphaAgentPersona
import com.scalper.bot.engine.ScalperBotPersona
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.trading.AutoTradeController
import com.scalper.bot.trading.DayTradingBotPersona
import com.scalper.bot.trading.DepartmentStore
import com.scalper.bot.trading.OrderLedger
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.agents.CycleDecision
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.history.EventType
import com.scalper.bot.agents.Stance
import com.scalper.bot.agents.StrategyStatus
import com.scalper.bot.strategy.BacktestResult
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BgBlack
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun fmtTime(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(ms))
private fun f2(d: Double): String = String.format(Locale.US, "%.2f", d)

@Composable
fun AgentsScreen() {
    val hub = AppGraph.hub
    val pairs = com.scalper.bot.trading.PairStore.selection.all
        .map { Triple(it, "Bitget", "Cipher") }
    val scope = rememberCoroutineScope()
    var pairIdx by remember { mutableIntStateOf(0) }
    val rev = hub.revision                       // read so the lists below refresh after each cycle/trade
    val report = hub.lastReport
    val book = remember(rev) { hub.book.snapshot().sortedBy { it.status.ordinal } }
    var ledgerPeriod by rememberSaveable { mutableStateOf(ExportRange.TODAY) }
    var reportPeriod by rememberSaveable { mutableStateOf(ExportRange.TODAY) }
    val zone = ZoneId.systemDefault()
    val ledgerAll = remember(rev) { hub.ledger.entries().asReversed() }
    val ledgerInPeriod = ledgerAll.filter { ledgerPeriod.contains(it.atMs, zone) }
    val ledger = ledgerInPeriod.take(40)
    val journal = remember(rev) { hub.fullJournal().sortedByDescending { it.atMs } }
    val reportsInPeriod = journal.filter { reportPeriod.contains(it.atMs, zone) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgBlack),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { SessionCard() }
        item { SessionReportList() }
        item { AgentVoteCard() }
        item { CouncilCard() }
        item { CompactAgentRoster() }

        item {
            Card("Agent Lab") {
                Text("Run a research cycle for the selected Forex pair. This is analysis only; this button does not place orders.", color = TextSecondary, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pairs.forEachIndexed { i, p ->
                        val sel = i == pairIdx
                        Surface(
                            color = if (sel) BullCyan else SurfacePill,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.clickable { pairIdx = i }
                        ) {
                            Text(
                                "${p.first} • ${p.second}", color = if (sel) BgBlack else TextPrimary,
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Button(
                    onClick = {
                        pairs.getOrNull(pairIdx)?.let { p ->
                            scope.launch { hub.runCycle(p.first, p.second, 10.0, 10, p.third) }
                        }
                    },
                    enabled = !hub.running && pairs.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgBlack),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (hub.running) "Running..." else "Run agent cycle", fontWeight = FontWeight.Bold) }
                Text(hub.status, color = TextSecondary, fontSize = 12.sp)
                Button(onClick = { hub.opportunityMode = !hub.opportunityMode }, colors = ButtonDefaults.buttonColors(containerColor = if (hub.opportunityMode) BearRed else SurfacePill, contentColor = TextPrimary), modifier = Modifier.fillMaxWidth()) { Text(if (hub.opportunityMode) "Opportunity mode ON • looser gates / higher risk" else "Opportunity mode OFF • standard gates") }
                Text(if (hub.opportunityMode) "More permissive research filters; execution safeguards remain enforced." else "Standard evidence thresholds are active.", color = TextSecondary, fontSize = 10.sp)
            }
        }

        if (report != null) {
            item {
                val color = when (report.decision) {
                    CycleDecision.TRADE -> BullCyan
                    CycleDecision.BLOCKED -> BearRed
                    else -> TextPrimary
                }
                Card("Latest agent cycle") {
                    Text(
                        "${report.decision} • ${report.intent?.symbol ?: "No qualified pair"} • ${report.dataLabel}",
                        color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${fmtTime(report.atMs)} • ${report.session?.name ?: "Outside session"} • ${if (report.sessionGate?.allowed == true) "Gate passed" else "Execution gated"}",
                        color = TextSecondary, fontSize = 10.sp
                    )
                }
            }
        }

    }
}

@Composable
private fun Card(title: String, content: @Composable () -> Unit) {
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun Phase(role: AgentRole, text: String) {
    Column {
        Text(role.label, color = BullCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(text, color = TextPrimary, fontSize = 12.sp)
    }
}

@Composable
private fun Metric(label: String, r: BacktestResult) {
    val c = if (r.netPct > 0) BullCyan else BearRed
    Text(
        "$label: ${r.trades} trades, PF ${f2(r.profitFactor)}, net ${f2(r.netPct)}%, max DD ${f2(r.maxDrawdownPct)}%",
        color = c, fontSize = 11.sp
    )
}


/** Compact roster: detailed agent decisions and event history are retained in the session PDF. */
@Composable
private fun CompactAgentRoster() {
    val events = AgentActivityBus.events
    val cfg = DepartmentStore.config
    val mode = TradingModeStore.current()
    val liveOrders = OrderLedger.all().filter { it.mode == TradingModeStore.LIVE && it.active }
    val sessionOpen = SessionSchedule.status(System.currentTimeMillis()).canTrade
    val workflowActive = events.mapNotNull { it.role }.toSet()

    Card("Agent roster • 35 specialists") {
        Text("14 workflow agents • 8 Alpha analysts • 8 scalping bots • 5 day-trading bots", color = TextSecondary, fontSize = 10.sp)
        Text("Workflow: ${AgentRole.values().count { it in workflowActive }}/14 recently active", color = BullCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(AgentRole.values().joinToString("  •  ") { it.label }, color = TextSecondary, fontSize = 10.sp)
        Text("Alpha analysts: ${AlphaAgentPersona.values().joinToString(" • ") { it.agentName }}", color = TextSecondary, fontSize = 10.sp)
        Text("Scalping squad: ${ScalperBotPersona.values().joinToString(" • ") { it.botName }}", color = TextSecondary, fontSize = 10.sp)
        val dayStatus = when {
            !cfg.dayEnabled -> "OFF"
            !AutoTradeController.isRunning -> "PAUSED"
            mode == TradingModeStore.LIVE && !cfg.liveDaySquadEnabled -> "LIVE GATED"
            !sessionOpen -> "MARKET CLOSED"
            mode == TradingModeStore.LIVE && liveOrders.isNotEmpty() -> "LIVE • ${liveOrders.size} open"
            mode == TradingModeStore.LIVE -> "LIVE SCANNING"
            else -> "LIVE SCANNING"
        }
        Text("Day-trading squad: $dayStatus", color = if (dayStatus.contains("open", true)) BullCyan else TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text("Individual votes, rationales, strategy statistics, rejected ideas and complete activity are included in session PDF reports.", color = TextSecondary, fontSize = 10.sp)
    }
}

private data class ActivityRow(
    val atMs: Long,
    val title: String,
    val symbol: String,
    val text: String,
    val color: Color
)
