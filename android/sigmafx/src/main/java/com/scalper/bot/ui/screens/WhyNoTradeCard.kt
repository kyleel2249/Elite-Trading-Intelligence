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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.history.BlockGroup
import com.scalper.bot.history.BlockedSignals
import com.scalper.bot.history.DecisionAudit
import com.scalper.bot.trading.PhoneWatchdog
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val WINDOW_MS = 24 * 60 * 60_000L

/** Which checks stopped signals on this account in the last 24 hours. */
@Composable
fun WhyNoTradeCard(mode: String) {
    var refresh by remember { mutableStateOf(0) }
    var groups by remember { mutableStateOf<List<BlockGroup>?>(null) }
    val time = remember { SimpleDateFormat("d MMM HH:mm", Locale.US) }
    LaunchedEffect(mode, refresh) {
        groups = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            runCatching { BlockedSignals.summarise(DecisionAudit.between(now - WINDOW_MS, now), mode) }.getOrDefault(emptyList())
        }
    }
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Why no trade? (${mode.uppercase(Locale.US)}, last 24 hours)", color = TextPrimary, fontSize = 14.sp)
            Text(PhoneWatchdog.status, color = TextSecondary, fontSize = 10.sp)
            TextButton(onClick = { refresh++ }) { Text("Refresh") }
            val shown = groups
            when {
                shown == null -> Text("Reading the decision log...", color = TextSecondary, fontSize = 11.sp)
                shown.isEmpty() -> Text("Nothing was blocked. If the bots are idle, check that auto-trading is on.", color = TextSecondary, fontSize = 11.sp)
                else -> shown.take(12).forEach { g ->
                    Column {
                        Text("${g.kind.label}: ${g.check} (${g.count}x)", color = TextPrimary, fontSize = 12.sp)
                        Text("${time.format(Date(g.latest.atMs))} ${g.latest.symbol}: ${g.latest.reason.take(180)}", color = TextSecondary, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}
