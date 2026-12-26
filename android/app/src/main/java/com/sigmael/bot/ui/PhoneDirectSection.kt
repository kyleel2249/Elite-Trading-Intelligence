package com.sigmael.bot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sigmael.bot.domain.BitgetKeys
import com.sigmael.bot.domain.DirectPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val Accent = Color(0xFF22D3EE)
private val Positive = Color(0xFF0ECB81)
private val Negative = Color(0xFFF6465D)

/** Keys, limits, open positions and the emergency close for trading straight from this phone. */
@Composable
fun PhoneDirectSection(state: TradeDeskState) {
    val phone = state.phone
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var confirmClose by remember { mutableStateOf(false) }
    var positions by remember { mutableStateOf<List<DirectPosition>>(emptyList()) }

    fun run(block: suspend () -> String) {
        if (busy) return
        busy = true
        note = "Working…"
        scope.launch {
            note = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Request failed."
            } finally {
                busy = false
                state.refreshPhone()
            }
        }
    }

    Section("Phone-direct trading") {
        Text("Live orders are signed on this phone and go straight to Bitget. Your keys stay encrypted on this device.", fontSize = 12.sp, color = Color.LightGray)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (state.phoneEnabled) "ON · max %.0f USDT per order · %d agent orders a day".format(phone.maxNotional, phone.maxDailyOrders) else "OFF", fontSize = 12.sp, color = Color.White, modifier = Modifier.weight(1f))
            Switch(checked = state.phoneEnabled, enabled = !busy, onCheckedChange = { on ->
                when {
                    on && !phone.hasKeys -> editing = true
                    on -> { phone.enabled = true; state.refreshPhone(); run { phone.test() } }
                    else -> { phone.agentsOn = false; phone.enabled = false; state.refreshPhone(); note = "Phone-direct is off. Open positions are no longer watched by this phone." }
                }
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Keys and limits", Accent, !busy, Modifier.weight(1f)) { editing = true }
            Action("Test", Accent, !busy && phone.hasKeys, Modifier.weight(1f)) { run { phone.test() } }
        }
        if (phone.hasKeys) {
            Action("Show open positions", Accent, !busy, Modifier.fillMaxWidth()) {
                run { positions = phone.positions(); if (positions.isEmpty()) "No open positions." else "${positions.size} open." }
            }
            positions.forEach { p ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${p.symbol} ${if (p.long) "LONG" else "SHORT"} ${p.size}\nentry ${p.entry} · PnL %.2f".format(p.pnl), fontSize = 12.sp, color = if (p.pnl >= 0) Positive else Negative, modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = { run { phone.close(p).also { positions = phone.positions() } } }) { Text("Close") }
                }
            }
            Action("Stop agents and close all", Negative, !busy, Modifier.fillMaxWidth()) { confirmClose = true }
        }
        Text("Trailing stops are placed only while this phone is running and online. A losing position has no stop loss.", fontSize = 11.sp, color = Negative)
        if (note.isNotBlank()) Text(note, fontSize = 12.sp, color = Accent)
    }

    if (confirmClose) AlertDialog(
        onDismissRequest = { confirmClose = false },
        title = { Text("Close everything?") },
        text = { Text("Stops the phone agents, cancels pending orders and market-closes all Gold, GBP and EUR positions.") },
        confirmButton = { TextButton(onClick = { confirmClose = false; run { phone.closeAll().also { positions = emptyList() } } }) { Text("Close all") } },
        dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Cancel") } }
    )

    if (editing) BitgetKeysDialog(
        state,
        onClose = { editing = false },
        onRemoved = { positions = emptyList(); editing = false; note = "Keys removed from this phone." },
        onSaved = { editing = false; run { phone.test() } },
        onInvalid = { note = "Fill in all three key fields and positive limits." }
    )
}

/** The phone's encrypted Bitget key vault and order limits. */
@Composable
fun BitgetKeysDialog(state: TradeDeskState, onClose: () -> Unit, onRemoved: () -> Unit, onSaved: () -> Unit, onInvalid: () -> Unit = {}) {
    val phone = state.phone
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var notional by remember { mutableStateOf("%.0f".format(java.util.Locale.US, phone.maxNotional)) }
    var daily by remember { mutableStateOf(phone.maxDailyOrders.toString()) }
    var problem by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Bitget keys and limits") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Use a key with futures trading only. Leave withdrawal and transfer OFF." + if (phone.hasKeys) " Leave the three key fields empty to keep the saved key." else "", fontSize = 12.sp)
                Secret("API key", key) { key = it }
                Secret("API secret", secret) { secret = it }
                Secret("Passphrase", passphrase) { passphrase = it }
                OutlinedTextField(notional, { notional = it }, label = { Text("Max USDT per order") }, singleLine = true)
                OutlinedTextField(daily, { daily = it }, label = { Text("Max agent orders per day") }, singleLine = true)
                if (problem.isNotBlank()) Text(problem, fontSize = 12.sp, color = Negative)
                if (phone.hasKeys) TextButton(onClick = { phone.forgetKeys(); state.refreshPhone(); onRemoved() }) { Text("Remove keys") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val keys = BitgetKeys(key.trim(), secret.trim(), passphrase.trim())
                val cap = notional.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }
                val count = daily.toIntOrNull()?.takeIf { it > 0 }
                val replacing = key.isNotBlank() || secret.isNotBlank() || passphrase.isNotBlank() || !phone.hasKeys
                if (cap == null || count == null || (replacing && !keys.complete)) {
                    problem = "Fill in all three key fields and positive limits."
                    onInvalid()
                } else {
                    phone.maxNotional = cap
                    phone.maxDailyOrders = count
                    if (replacing) phone.saveKeys(keys)
                    phone.enabled = true
                    state.refreshPhone()
                    onSaved()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
private fun Secret(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, visualTransformation = if (value.isEmpty()) VisualTransformation.None else PasswordVisualTransformation())
}
