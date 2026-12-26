package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.accounting.CheckStatus
import com.scalper.bot.accounting.EquitySource
import com.scalper.bot.accounting.LiveAccounting
import com.scalper.bot.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LiveWarnAmber = Color(0xFFFFB020)

private fun liveUsd(v: Double?): String = v?.let { String.format(Locale.US, "%,.2f", it) } ?: "—"
private fun liveSigned(v: Double?): String = v?.let { String.format(Locale.US, "%+,.2f", it) } ?: "—"
private fun liveClock(ms: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ms))
private fun livePnlColor(v: Double?): Color = if (v == null || v >= 0.0) BullCyan else BearRed

/** LIVE equity, realised profit and the reconciliation against Bitget's own account figures. */
@Composable
fun LiveAccountCard() {
    var s by remember { mutableStateOf(LiveAccounting.snapshot()) }
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        while (true) {
            s = LiveAccounting.snapshot()
            delay(2000)
        }
    }
    val e = s.equity
    val recon = s.reconciliation
    val status = recon?.status ?: CheckStatus.UNAVAILABLE
    val badge = when (status) {
        CheckStatus.OK -> "RECONCILED WITH BITGET" to BullCyan
        CheckStatus.WARN -> "SMALL DIFFERENCES" to LiveWarnAmber
        CheckStatus.MISMATCH -> "DOES NOT MATCH BITGET" to BearRed
        CheckStatus.UNAVAILABLE -> "NOT YET RECONCILED" to TextSecondary
    }
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("LIVE account • Bitget USDT-M", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(badge.first, color = badge.second, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
            }
            Text(
                "Equity ${liveUsd(e?.equityUsd)} USDT" + when (e?.source) { EquitySource.ESTIMATED -> " (estimated)"; else -> "" },
                color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp
            )
            Text("Wallet ${liveUsd(e?.walletUsd)} • Unrealised ${liveSigned(e?.unrealizedUsd)} • Available ${liveUsd(e?.availableUsd)}", color = TextSecondary, fontSize = 11.sp)
            Text("Realised profit today ${liveSigned(s.today?.netRealized)} USDT", color = livePnlColor(s.today?.netRealized), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            val all = s.allTime
            Text(
                if (all == null) "Realised profit since import —" else
                    "Realised profit since ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(s.coverageStartMs))} ${liveSigned(all.netRealized)} USDT • gross ${liveSigned(all.grossRealized)} • fees −${liveUsd(all.fees)} • funding ${liveSigned(all.funding)}",
                color = livePnlColor(all?.netRealized), fontSize = 11.sp
            )
            Text("${s.closedTrades} closed trades • net ${liveSigned(s.closedTradesNet)} • open-position fees/funding ${liveSigned(s.openPositionNet)}", color = TextSecondary, fontSize = 10.sp)
            if (s.problem.isNotEmpty()) Text(s.problem, color = BearRed, fontSize = 10.sp)
            Text(
                if (s.lastSyncAtMs == 0L) "Waiting for the first sync…" else "Synced ${liveClock(s.lastSyncAtMs)}" + if (s.syncing) " • syncing…" else "",
                color = TextSecondary, fontSize = 10.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { scope.launch { LiveAccounting.syncNow() } }, enabled = !s.syncing) { Text("Sync now", color = BullCyan, fontSize = 11.sp) }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide reconciliation" else "Show reconciliation", color = BullCyan, fontSize = 11.sp) }
            }
            if (expanded) {
                if (recon == null) Text("No reconciliation yet.", color = TextSecondary, fontSize = 11.sp)
                recon?.checks?.forEach { c ->
                    val color = when (c.status) { CheckStatus.OK -> BullCyan; CheckStatus.WARN -> LiveWarnAmber; CheckStatus.MISMATCH -> BearRed; CheckStatus.UNAVAILABLE -> TextSecondary }
                    Text("${c.status} • ${c.name}", color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("JP SIGMA ${liveUsd(c.jp)} • Bitget ${liveUsd(c.bitget)} • difference ${liveSigned(c.diff)} (tolerance ${liveUsd(c.tolerance)})", color = TextPrimary, fontSize = 10.sp)
                    Text(c.note, color = TextSecondary, fontSize = 10.sp)
                }
                recon?.notes?.forEach { Text("• $it", color = TextSecondary, fontSize = 10.sp) }
                Text(
                    "If the wallet balance differs because of a deposit, withdrawal or transfer the ledger cannot see, measure it again from Bitget's current figure.",
                    color = TextSecondary, fontSize = 10.sp
                )
                TextButton(onClick = { scope.launch { LiveAccounting.reanchor() } }, enabled = !s.syncing) { Text("Measure wallet from Bitget again", color = LiveWarnAmber, fontSize = 11.sp) }
            }
        }
    }
}
