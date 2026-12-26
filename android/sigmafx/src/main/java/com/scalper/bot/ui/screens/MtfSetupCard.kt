package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.MtfEvidence
import com.scalper.bot.trading.MtfSetupStore
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary

/** The evidence behind the current GBPUSD H4/H1/M5 decision and how the setup got there. */
@Composable
fun MtfSetupCard(autoRunning: Boolean) {
    val track = MtfSetupStore.track
    val now = MtfSetupStore.latest
    var showHistory by remember { mutableStateOf(false) }
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("GBPUSD setup state", color = TextPrimary, fontSize = 14.sp)
            if (now == null) {
                Text("No evaluation yet. Turn auto-trading on to start reading closed candles.", color = TextSecondary, fontSize = 11.sp)
                return@Column
            }
            now.rows().forEach { (label, value) -> Text("$label: $value", color = if (label == "Stage") TextPrimary else TextSecondary, fontSize = 11.sp) }
            Text(
                if (!autoRunning) "Auto-trading is off: this is the last reading, not a live one."
                else if (MtfSetupStore.nextDueMs > 0L) "Re-evaluates after ${MtfEvidence.utc(MtfSetupStore.nextDueMs)}."
                else "Re-evaluates on the next scan.",
                color = TextSecondary, fontSize = 10.sp
            )
            track.lastEnded?.let {
                Text("Last ended setup (${MtfEvidence.utc(it.atMs)}): ${it.to.label}. ${it.reason}", color = TextSecondary, fontSize = 10.sp)
            }
            Text("${track.evaluations} evaluation(s), ${track.unchangedScans} unchanged scan(s) skipped, ${track.setupsSeen} distinct setup(s)",
                color = TextSecondary, fontSize = 10.sp)
            TextButton(onClick = { showHistory = !showHistory }) { Text(if (showHistory) "Hide stage changes" else "Show stage changes") }
            if (showHistory) {
                if (track.history.isEmpty()) Text("No stage changes yet.", color = TextSecondary, fontSize = 10.sp)
                track.history.asReversed().forEach {
                    Text("${MtfEvidence.utc(it.atMs)}  ${it.from?.label ?: "Start"} -> ${it.to.label}: ${it.reason}", color = TextSecondary, fontSize = 10.sp)
                }
            }
        }
    }
}
