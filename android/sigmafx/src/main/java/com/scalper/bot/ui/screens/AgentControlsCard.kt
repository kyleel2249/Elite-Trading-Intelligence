package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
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
import com.scalper.bot.trading.AgentControls
import com.scalper.bot.trading.AgentSwitch
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary

/** Off / Live per agent, and the Live loss limit that disables an agent. */
@Composable
fun AgentControlsCard() {
    val version = AgentControls.version
    var open by remember { mutableStateOf(false) }
    var limitText by remember { mutableStateOf(AgentControls.lossLimitUsd().takeIf { it > 0.0 }?.toString().orEmpty()) }
    val roster = remember(version) { AgentControls.roster() }
    val limit = remember(version) { AgentControls.lossLimitUsd() }
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Agent permissions", color = TextPrimary, fontSize = 14.sp)
            Text("Live is the only execution mode. Off prevents new entries; exchange positions remain managed.", color = TextSecondary, fontSize = 10.sp)
            OutlinedTextField(
                value = limitText,
                onValueChange = { limitText = it.filter { c -> c.isDigit() || c == '.' } },
                label = { Text("Disable after this Live loss (USDT, empty = off)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { AgentControls.setLossLimit(limitText.toDoubleOrNull() ?: 0.0) }) { Text("Save limit") }
                Text(if (limit > 0.0) "Active: $limit USDT" else "Automatic disable is off", color = TextSecondary, fontSize = 10.sp)
            }
            TextButton(onClick = { open = !open }) { Text(if (open) "Hide agents" else "Show ${roster.size} agents") }
            if (open) roster.forEach { (id, label) ->
                val state = AgentControls.state(id)
                Column(Modifier.fillMaxWidth()) {
                    Text(label, color = TextPrimary, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AgentSwitch.values().forEach { option ->
                            TextButton(onClick = { AgentControls.setSwitch(id, option) }) {
                                Text(option.label, color = if (state.switch == option) BullCyan else TextSecondary)
                            }
                        }
                        if (state.disabledAfterLoss && limit > 0.0) TextButton(onClick = { AgentControls.restore(id) }) { Text("Restore", color = BearRed) }
                    }
                    if (state.disabledAfterLoss && limit > 0.0) Text("Stopped after losing $limit USDT. It stays off until you restore it.", color = BearRed, fontSize = 10.sp)
                }
            }
        }
    }
}
