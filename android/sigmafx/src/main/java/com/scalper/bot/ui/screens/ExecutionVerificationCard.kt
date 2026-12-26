package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.ExecutionVerification
import com.scalper.bot.trading.PhoneVerification
import com.scalper.bot.trading.VerificationReport
import com.scalper.bot.trading.VerificationRun
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun label(stage: String) = stage.lowercase(Locale.US).replace('_', ' ').replaceFirstChar { it.uppercase() }
private fun time(at: Long) = SimpleDateFormat("dd MMM HH:mm:ss", Locale.US).format(Date(at))
private fun colour(status: String) = when (status) { "PASSED" -> BullCyan; "FAILED" -> BearRed; else -> TextSecondary }

/** Proof, stage by stage, that an order really travelled from market data to a reconciled close on Bitget. */
@Composable
fun ExecutionVerificationCard() {
    var report by remember { mutableStateOf<VerificationReport?>(null) }
    var phoneRuns by remember { mutableStateOf(PhoneVerification.report()) }
    var checks by remember { mutableStateOf<List<String>>(emptyList()) }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(expanded) {
        report = ExecutionVerification.load() ?: report
        phoneRuns = PhoneVerification.report()
        while (expanded) {
            delay(30_000)
            report = ExecutionVerification.load() ?: report
            phoneRuns = PhoneVerification.report()
        }
    }

    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
                Text("End-to-end verification ${if (expanded) "▲" else "▼"}", color = TextPrimary, fontSize = 13.sp)
                val current = report
                val verified = (current?.verified ?: 0) + phoneRuns.count { it.outcome == "VERIFIED" }
                Text(
                    when {
                        verified > 0 -> "$verified order(s) verified through all 8 stages"
                        current == null && phoneRuns.isEmpty() -> "No report from the server yet"
                        else -> "NOT PROVEN: no order has passed all 8 stages"
                    },
                    color = if (verified > 0) BullCyan else BearRed, fontSize = 11.sp
                )
            }
            if (!expanded) return@Column
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        ExecutionVerification.advance(); PhoneVerification.advance()
                        report = ExecutionVerification.load() ?: report
                        phoneRuns = PhoneVerification.report()
                        busy = false
                    }
                }) { Text("Check Bitget now", fontSize = 11.sp) }
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch { busy = true; checks = PhoneVerification.probe() + ExecutionVerification.probe(); busy = false }
                }) { Text("Test reads (no order)", fontSize = 11.sp) }
            }
            checks.forEach { Text(it, color = if ("FAILED" in it) BearRed else TextSecondary, fontSize = 10.sp) }
            report?.totals?.forEach { t ->
                Text("${label(t.stage)}: ${t.passed} passed, ${t.failed} failed, ${t.pending} pending" + (t.lastFailure?.let { ". Last failure: $it" } ?: ""),
                    color = if (t.failed > 0) TextPrimary else TextSecondary, fontSize = 10.sp)
            }
            val onPhone = phoneRuns.map { it.clientOrderId }.toSet()
            if (phoneRuns.isNotEmpty()) Text("Sent from this phone, checked against Bitget here", color = TextPrimary, fontSize = 12.sp)
            phoneRuns.take(5).forEach { RunRows(it) }
            val serverRuns = report?.runs?.filter { it.clientOrderId !in onPhone }.orEmpty()
            if (serverRuns.isNotEmpty()) Text("Server records", color = TextPrimary, fontSize = 12.sp)
            serverRuns.take(5).forEach { RunRows(it) }
        }
    }
}

@Composable
private fun RunRows(run: VerificationRun) {
    Text("${run.symbol} ${run.side} · ${run.outcome.replace('_', ' ')} · ${time(run.createdAt)}", color = TextPrimary, fontSize = 11.sp)
    run.stages.forEach { s ->
        Text("${label(s.stage)}: ${s.status.replace('_', ' ')} at ${time(s.at)}" + (s.reason?.let { " - $it" } ?: ""),
            color = colour(s.status), fontSize = 10.sp)
    }
}
