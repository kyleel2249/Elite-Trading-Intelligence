package com.sigmael.bot.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sigmael.bot.data.TradeApiClient
import com.sigmael.bot.data.TradeNote
import kotlinx.coroutines.CancellationException

private val Muted = Color(0xFF8B94A3)
private val Accent = Color(0xFF22D3EE)
private val MODES = listOf("demo" to "Demo", "live" to "Live")

/** Alerts shown from the page header. The system notifications are still sent by TradeAlerts. */
class AlertsState(context: Context, private val api: TradeApiClient = TradeApiClient()) {
    private val prefs = context.applicationContext.getSharedPreferences("alerts_header", Context.MODE_PRIVATE)
    private val notesByMode = mutableStateMapOf<String, List<TradeNote>>()
    private val errors = mutableStateMapOf<String, String>()
    private var seen by mutableStateOf(MODES.associate { it.first to prefs.getLong(it.first, 0L) })

    val unread: Int
        get() = notesByMode.entries.sumOf { (mode, notes) -> notes.count { it.at > (seen[mode] ?: 0L) } }

    suspend fun refresh() {
        for ((mode, _) in MODES) {
            try {
                notesByMode[mode] = api.notifications(mode).sortedByDescending { it.at }
                errors.remove(mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[mode] = e.message ?: "Alerts unavailable."
            }
        }
    }

    private fun markRead(mode: String) {
        val newest = notesByMode[mode]?.firstOrNull()?.at ?: return
        if (newest <= (seen[mode] ?: 0L)) return
        seen = seen + (mode to newest)
        prefs.edit().putLong(mode, newest).apply()
    }

    @Composable
    fun Dialog(onDismiss: () -> Unit) {
        var mode by androidx.compose.runtime.remember { mutableStateOf("demo") }
        val notes = notesByMode[mode].orEmpty()
        LaunchedEffect(Unit) { refresh() }
        LaunchedEffect(mode, notes.firstOrNull()?.at) { markRead(mode) }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Trade alerts") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row {
                        MODES.forEach { (wire, label) ->
                            TextButton(onClick = { mode = wire }) { Text(label, color = if (wire == mode) Accent else Muted) }
                        }
                    }
                    errors[mode]?.let { Text(it, fontSize = 12.sp, color = Color(0xFFF59E0B)) }
                    if (notes.isEmpty() && errors[mode] == null) Text("No alerts yet. Trade, TPSL and exchange events appear here.", color = Muted)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(notes, key = { it.id }) { note ->
                            Column {
                                Text(note.title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(note.body, fontSize = 13.sp)
                                Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(note.at)), fontSize = 11.sp, color = Muted)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
        )
    }
}
