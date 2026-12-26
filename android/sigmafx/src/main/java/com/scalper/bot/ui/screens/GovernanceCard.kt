package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.ApprovalStandard
import com.scalper.bot.history.Hypotheses
import java.time.ZoneId
import com.scalper.bot.trading.RejectedRegistry
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The approval standard and the strategies it has rejected. A rejection ends only when you release it here. */
@Composable
fun GovernanceCard() {
    var rejected by remember { mutableStateOf(RejectedRegistry.all()) }
    val format = remember { SimpleDateFormat("d MMM HH:mm", Locale.US) }
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Strategy approval standard", color = TextPrimary, fontSize = 14.sp)
            Text(ApprovalStandard.describe(), color = TextSecondary, fontSize = 10.sp)
            Text("Rejected strategies: ${rejected.size}. They never return on their own.", color = TextSecondary, fontSize = 10.sp)
            rejected.take(20).forEach { r ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.key.take(60) + if (r.liveOnly) " (Live only)" else "", color = TextPrimary, fontSize = 11.sp)
                        Text("${format.format(Date(r.atMs))} • ${r.source} • ${r.reason}", color = TextSecondary, fontSize = 9.sp)
                    }
                    TextButton(onClick = { RejectedRegistry.release(r.key); rejected = RejectedRegistry.all() }) { Text("Release") }
                }
            }
            val filters = remember { Hypotheses.report(Hypotheses.records(), ZoneId.systemDefault(), null) }
            if (filters.isNotEmpty()) {
                Text("Hypothesis Ledger", color = TextPrimary, fontSize = 12.sp)
                filters.take(20).forEach { Text(it, color = TextSecondary, fontSize = 9.sp) }
            }
        }
    }
}
