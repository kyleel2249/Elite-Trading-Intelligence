package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.NetProfitTpsl
import com.scalper.bot.ui.theme.BearRed
import java.util.Locale

/**
 * Edits one position's take-profit and stop. Only prices on the net-profit side are accepted. [onSave] receives a null
 * take-profit when it was not edited, and a null stop when the field is blank (automatic).
 */
@Composable
internal fun TpslDialog(
    title: String, side: String, entry: Double, mark: Double?, heldTp: Double?, chosenStop: Double?,
    confirmLabel: String, onSave: (Double?, Double?) -> Unit, onDismiss: () -> Unit
) {
    fun show(v: Double?) = v?.let { String.format(Locale.US, "%.5f", it) } ?: ""
    val startTp = remember { show(heldTp) }
    var tpText by remember { mutableStateOf(startTp) }
    var stopText by remember { mutableStateOf(show(chosenStop)) }
    fun number(text: String) = text.trim().replace(',', '.').toDoubleOrNull()
    val tp = if (tpText.trim() == startTp) null else number(tpText)
    val stop = number(stopText)
    val error = when {
        tpText.trim() != startTp && tp == null -> "Enter a take-profit price."
        stopText.isNotBlank() && stop == null -> "Enter a stop price, or leave it blank."
        else -> NetProfitTpsl.refusal(side, entry, mark, tp, stop, heldTp)
    }
    val direction = if (side.equals("SHORT", true)) "below" else "above"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Entry ${show(entry)}" + (mark?.let { " • Current ${show(it)}" } ?: ""), fontSize = 12.sp)
                OutlinedTextField(
                    value = tpText, onValueChange = { tpText = it }, singleLine = true,
                    label = { Text("Take-profit: $direction ${show(NetProfitTpsl.price(side, entry, NetProfitTpsl.MIN_TP_PCT))}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                OutlinedTextField(
                    value = stopText, onValueChange = { stopText = it }, singleLine = true,
                    label = { Text("Stop: $direction ${show(NetProfitTpsl.price(side, entry, NetProfitTpsl.MIN_STOP_PCT))}, blank = auto") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                Text("A stop is placed only after the price has passed it. Automatic never loosens a stop already in place.", fontSize = 11.sp)
                if (error != null) Text(error, color = BearRed, fontSize = 11.sp)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(tp, stop) }, enabled = error == null) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
