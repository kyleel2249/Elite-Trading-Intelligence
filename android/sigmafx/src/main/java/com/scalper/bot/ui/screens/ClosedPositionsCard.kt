package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.AppGraph
import com.scalper.bot.accounting.LedgerTrade
import com.scalper.bot.accounting.LiveAccounting
import com.scalper.bot.agents.TradeReport
import com.scalper.bot.trading.ClosedCost
import com.scalper.bot.trading.PairNet
import com.scalper.bot.trading.PairNetSummary
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private class ClosedView(
    val live: List<LedgerTrade> = emptyList(),
    val pairs: List<PairNet> = emptyList(),
    val liveProblem: String = ""
)

/** Closed positions and net profit by pair after costs. Collapsed until asked for. */
@Composable
internal fun ClosedPositionsCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    var view by remember { mutableStateOf(ClosedView()) }
    LaunchedEffect(open) {
        while (open) {
            view = withContext(Dispatchers.IO) {
                val snapshot = LiveAccounting.snapshot()
                val live = snapshot.closedTradeDetails.sortedByDescending { it.closedAtMs }
                // Totals per pair cover every closed trade, not only the 30 listed below.
                val pairs = PairNetSummary.summarize(
                    live.map { ClosedCost(it.symbol, "LIVE", it.grossPnl, it.fees, it.funding, it.net, !it.feesKnown) }
                )
                ClosedView(live.take(30), pairs, snapshot.problem)
            }
            delay(5000)
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (open) "CLOSED POSITIONS • NET AFTER COSTS  ▲" else "CLOSED POSITIONS • NET AFTER COSTS  ▼",
            color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 10.dp))
        if (!open) return@Column
        if (view.live.isEmpty()) {
            Text("No closed trades yet. Live results are populated from Bitget fills, fees and funding.", color = TextSecondary, fontSize = 10.sp)
        }
        if (view.pairs.isNotEmpty()) Text("Net profit by pair", color = BullCyan, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
        view.pairs.forEach { PairNetSummaryCard(it) }
        if (view.live.isNotEmpty()) Text("Live trade history", color = TextSecondary, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
        view.live.forEach { LiveClosedTradeCard(it, view.liveProblem) }
    }
}
