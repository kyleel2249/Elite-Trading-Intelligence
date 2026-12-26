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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.agents.LossQueue
import com.scalper.bot.trading.AutoTradeController
import com.scalper.bot.trading.CurrencyExposure
import com.scalper.bot.trading.OrderLedger
import com.scalper.bot.trading.ForexAutoTradePolicy
import com.scalper.bot.trading.TradingSettings
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.SessionStore
import com.scalper.bot.trading.TradingSession
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Asia/London/New York sessions and what the pre-session study found. */
@Composable
fun SessionCard() {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val status = SessionSchedule.status(now)
    val clock = remember { DateTimeFormatter.ofPattern("HH:mm") }
    fun local(ms: Long) = clock.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Trading sessions", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(if (SessionStore.sessionsOnly) status.label else "Session limit off: entries at any hour", color = BullCyan, fontSize = 11.sp)
                }
                Surface(color = BullCyan.copy(alpha = 0.14f), shape = RoundedCornerShape(8.dp)) {
                    Text("MANDATORY", color = BullCyan, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
                }
            }
            TradingSession.values().forEach { s ->
                val next = SessionSchedule.nextOpen(s, now)
                val open = SessionSchedule.isOpen(s, now)
                Text("${s.label}: ${if (open) "open now" else "opens ${local(next)}, study from ${local(next - SessionSchedule.STUDY_LEAD_MS)}"}", color = TextSecondary, fontSize = 10.sp)
            }
            Text("Bots and agents may enter in any session while the FX market is open. Existing positions stay managed when it is closed.", color = TextSecondary, fontSize = 10.sp)
            val window = remember(now / 60_000L) { ForexAutoTradePolicy.nextWindow(now) }
            Text(
                when {
                    ForexAutoTradePolicy.windowOpen(now) -> "Bot entries: OPEN"
                    window == null -> "Bot entries: closed"
                    else -> "Bot entries: closed. Next window in ${(window - now) / 3_600_000L}h ${(window - now) / 60_000L % 60}m"
                },
                color = BullCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold
            )
            val lean = CurrencyExposure.net(OrderLedger.openLive().map { it.symbol to it.side })
            if (lean.isNotEmpty()) Text("Live currency exposure: " + lean.entries.joinToString(", ") { "${it.key} ${if (it.value > 0) "+" else ""}${it.value}" }, color = TextPrimary, fontSize = 10.sp)
            var limit by remember { mutableIntStateOf(TradingSettings.maxPerCurrency) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Max positions leaning one way per currency: ${if (limit == 0) "off" else limit.toString()}", color = TextSecondary, fontSize = 10.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { TradingSettings.maxPerCurrency = limit - 1; limit = TradingSettings.maxPerCurrency }) { Text("−") }
                TextButton(onClick = { TradingSettings.maxPerCurrency = limit + 1; limit = TradingSettings.maxPerCurrency }) { Text("+") }
            }
            Text("Losses queued for the Critic: ${LossQueue.size()}", color = TextSecondary, fontSize = 10.sp)
            SessionStore.opportunities.take(5).forEach { Text("${it.symbol}: ${it.note}", color = TextPrimary, fontSize = 10.sp) }
        }
    }
}
