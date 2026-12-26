package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.RetestAgent
import com.scalper.bot.trading.RetestStore
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary

@Composable
private fun Toggle(on: Boolean, label: String, onClick: () -> Unit) {
    Surface(color = SurfacePill, shape = RoundedCornerShape(6.dp), modifier = Modifier.clickable(role = Role.Switch, onClickLabel = label) { onClick() }) {
        Text(if (on) "ON" else "OFF", color = if (on) BullCyan else TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(detail, color = TextSecondary, fontSize = 10.sp)
        }
        Toggle(on, title, onClick)
    }
}

/** Switches and live status for the FX break-and-retest agents. */
@Composable
fun RetestCard() {
    com.scalper.bot.trading.PairStore.selection // recompose when the pair selection changes
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("FX BREAK & RETEST AGENTS", color = BullCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            SwitchRow("Retest agents (Live orders)", "15m impulse → zone → close outside → retest → rejection, filtered by the 1h trend.", RetestStore.enabled) {
                RetestStore.setEnabledAll(!RetestStore.enabled)
            }
            if (!RetestStore.enabled) return@Column
            Text("Orders need the pair ticked in Pairs to trade. Press Start on Auto.", color = TextSecondary, fontSize = 10.sp)
            RetestAgent.values().forEach { a ->
                val target = when {
                    a.isCross -> "synthetic cross, signal only"
                    com.scalper.bot.trading.TradingUniverse.allows(a.contract) -> "Orders on ${a.contract}"
                    else -> "signal only until ${a.contract} is ticked"
                }
                SwitchRow("${a.symbol} • $target", RetestStore.status[a] ?: "Waiting for Auto to run.", RetestStore.agentOn(a)) { RetestStore.toggle(a) }
            }
        }
    }
}
