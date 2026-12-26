package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.AppGraph
import com.scalper.bot.council.CouncilStore
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.trading.BackendHealthMonitor
import com.scalper.bot.trading.DepartmentStore
import com.scalper.bot.trading.DeptRecords
import com.scalper.bot.trading.DeptTradeCodec
import com.scalper.bot.trading.EntryStopPolicy
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.LivePairStatus
import com.scalper.bot.trading.LiveReadiness
import com.scalper.bot.trading.LiveReadinessReport
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.PromotionGate
import com.scalper.bot.trading.SafetyGate
import com.scalper.bot.trading.TradingDept
import com.scalper.bot.trading.TradingSettings
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The same pair gates the trading loop applies before a department may place a real order. */
private fun livePairStatuses(): List<LivePairStatus> {
    val config = DepartmentStore.config
    val trades = DeptRecords.trades
    return TradingDept.values().flatMap { dept ->
        val switchedOn = config.enabled(dept) &&
            if (dept == TradingDept.SCALPING) config.liveDepartmentStrategies else config.liveDaySquadEnabled
        dept.pairs.map { symbol ->
            val refusal = if (!switchedOn) "${dept.label} Live switch is off"
            else CouncilStore.liveRefusal(DeptTradeCodec.strategyId(dept, "scan", emptyList()), symbol)
                ?: if (EntryPolicy.open) null else PromotionGate.liveRefusal(trades, dept, symbol)
            LivePairStatus(dept, symbol, refusal)
        }
    }
}

/** Live checklist next to the account switch: what is ready, what is not, and which pairs have earned real orders. */
@Composable
fun LiveReadinessCard(accountMode: String, autoRunning: Boolean) {
    val health by BackendHealthMonitor.health.collectAsState()
    val suspension by SafetyGate.suspension.collectAsState()
    var report by remember { mutableStateOf<LiveReadinessReport?>(null) }
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(accountMode, autoRunning, health, suspension) {
        while (true) {
            report = withContext(Dispatchers.IO) {
                LiveReadiness.evaluate(
                    nowMs = System.currentTimeMillis(),
                    accountLive = accountMode == TradingModeStore.LIVE,
                    autoRunning = autoRunning,
                    serverMode = health.backendMode,
                    serverBlocker = health.liveBlocker,
                    hasKeys = AppGraph.secureStore?.has(ExchangePolicy.ONLY_EXCHANGE) == true,
                    phoneExecution = TradingSettings.deviceExecution,
                    suspension = if (suspension.active) suspension.reason else null,
                    pairs = livePairStatuses()
                )
            }
            delay(10_000)
        }
    }

    val current = report ?: return
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
                Text("Live readiness ${if (expanded) "▲" else "▼"}", color = TextPrimary, fontSize = 13.sp)
                Text(current.headline, color = if (current.ready) BullCyan else TextSecondary, fontSize = 11.sp)
            }
            if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) {
                Text(EntryStopPolicy.entryProtection, color = BearRed, fontSize = 11.sp)
            }
            if (expanded) {
                current.checks.forEach { check ->
                    Text("${if (check.ok) "✓" else "✗"} ${check.label}: ${check.detail}",
                        color = if (check.ok) TextSecondary else TextPrimary, fontSize = 11.sp)
                }
                Text("Pairs (promotion is earned from trades)", color = TextPrimary, fontSize = 12.sp)
                current.pairs.forEach { pair ->
                    Text("${pair.dept.label} ${pair.symbol.removeSuffix("USDT")}: ${pair.refusal ?: "eligible for Live"}",
                        color = if (pair.eligible) BullCyan else TextSecondary, fontSize = 10.sp)
                }
                Text("Server Critic, risk limits and the evidence vote still check every order when it is sent.",
                    color = TextSecondary, fontSize = 10.sp)
            }
        }
    }
}
