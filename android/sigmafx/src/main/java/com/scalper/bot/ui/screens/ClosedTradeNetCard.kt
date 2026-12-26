package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.accounting.LedgerTrade
import com.scalper.bot.agents.TradeReport
import com.scalper.bot.trading.PairNet
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.util.Locale

/** Closed Live trade. Values are assembled from Bitget fills and funding bills. */
@Composable
internal fun LiveClosedTradeCard(trade: LedgerTrade, syncProblem: String) {
    val pnl = trade.net
    val color = if (pnl >= 0.0) BullCyan else BearRed
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${trade.symbol} ${trade.side}", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(String.format(Locale.US, "%+.4f USD", pnl), color = color, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Text("LIVE • CLOSED • BITGET LEDGER", color = TextSecondary, fontSize = 9.sp)
            CostLine("Gross realised P&L", trade.grossPnl)
            CostLine("Actual trading fees", -trade.fees)
            CostLine("Funding (signed)", trade.funding)
            CostLine("NET PROFIT AFTER COSTS", pnl, strong = true)
            if (!trade.feesKnown || syncProblem.isNotBlank()) {
                Text(
                    if (!trade.feesKnown) "Fee details are incomplete for one or more fills; net is provisional."
                    else "Bitget history sync is incomplete; this result may update when reconciliation finishes.",
                    color = BearRed, fontSize = 9.sp
                )
            } else {
                Text("Calculated from exchange-reported fills, fees and funding. Amounts may update if Bitget supplies later history records.",
                    color = TextSecondary, fontSize = 9.sp)
            }
        }
    }
}

/** Net profit per pair, after fees, execution charges and funding, over every closed trade in that account ledger. */
@Composable
internal fun PairNetSummaryCard(pair: PairNet) {
    val color = if (pair.net >= 0.0) BullCyan else BearRed
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(pair.symbol, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(String.format(Locale.US, "%+.4f USD", pair.net), color = color, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Text("${pair.mode} • ${pair.trades} closed trade(s) • ${pair.wins} profitable after costs", color = TextSecondary, fontSize = 9.sp)
            CostLine("Gross P&L", pair.gross)
            CostLine("Fees + charges", -pair.fees)
            CostLine("Funding", pair.funding)
            CostLine("NET PROFIT AFTER COSTS", pair.net, strong = true)
            if (pair.unverified > 0) {
                Text("${pair.unverified} older trade(s) did not record a cost breakdown: their result is in the net but not in the lines above.",
                    color = TextSecondary, fontSize = 9.sp)
            }
            if (pair.provisional > 0) {
                Text("${pair.provisional} live trade(s) have incomplete exchange fee detail; the net is provisional.", color = BearRed, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun CostLine(label: String, amount: Double, strong: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = if (strong) TextPrimary else TextSecondary, fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal, fontSize = if (strong) 11.sp else 10.sp)
        Text(String.format(Locale.US, "%+.4f USD", amount), color = if (strong) (if (amount >= 0.0) BullCyan else BearRed) else TextPrimary,
            fontWeight = if (strong) FontWeight.Bold else FontWeight.Medium, fontSize = if (strong) 11.sp else 10.sp)
    }
}
