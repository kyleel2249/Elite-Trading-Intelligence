package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.scalper.bot.trading.DayStyle
import com.scalper.bot.trading.DayStyleStats
import com.scalper.bot.trading.DayStyleStore
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.util.Locale

/** Per-bot style: Scalp only (default), or Scalp plus its day version. */
@Composable
fun DayStyleCard() {
    var open by remember { mutableStateOf(false) }
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Bot style: Scalp or Day", color = TextPrimary, fontSize = 14.sp)
            Text(
                "Switching a bot on adds a 15m day version (1h/4h trend filter, 2R target, up to 24h) beside its " +
                    "scalping behaviour, which does not change. Their orders go to Live. " +
                    "Auto-trading must be running.",
                color = TextSecondary, fontSize = 10.sp
            )
            TextButton(onClick = { open = !open }) { Text(if (open) "Hide bots" else "Choose bots (${DayStyleStore.enabled.size} on Day)") }
            if (open) DayStyle.bots.forEach { (id, name) ->
                val on = id in DayStyleStore.enabled
                val s = DayStyleStats.of(DayStyleStore.results[id].orEmpty())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("$name: ${if (on) "Scalp + Day test" else "Scalp"}", color = TextPrimary, fontSize = 12.sp)
                        Text(
                            if (s.trades == 0) "Day results: no closed trades yet"
                            else String.format(Locale.US, "Day: %d trades, %d wins, net %+.2f%%, avg win %+.2f%%, avg loss %+.2f%%, max drawdown %.2f%%",
                                s.trades, s.wins, s.netPct, s.avgWinPct, s.avgLossPct, s.maxDrawdownPct),
                            color = TextSecondary, fontSize = 9.sp
                        )
                    }
                    Switch(checked = on, onCheckedChange = { DayStyleStore.toggle(id) })
                }
            }
        }
    }
}
