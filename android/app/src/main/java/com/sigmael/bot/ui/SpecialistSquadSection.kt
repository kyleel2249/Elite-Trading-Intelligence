package com.sigmael.bot.ui

import androidx.compose.runtime.remember
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sigmael.bot.AgentService
import com.sigmael.bot.data.AgentStatus
import com.sigmael.bot.data.LeverageRange
import com.sigmael.bot.data.NativeCandle
import com.sigmael.bot.data.PhoneDirect
import com.sigmael.bot.data.TradeApiClient
import com.sigmael.bot.domain.Bar
import com.sigmael.bot.domain.DeskMode
import com.sigmael.bot.domain.DeskStyle
import com.sigmael.bot.domain.Lean
import com.sigmael.bot.domain.OrderTicket
import com.sigmael.bot.domain.Reading
import com.sigmael.bot.domain.SpecialistSquad
import com.sigmael.bot.domain.TradeRules
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val Muted = Color(0xFF8B94A3)
private val Accent = Color(0xFF22D3EE)
private val Positive = Color(0xFF0ECB81)
private val Negative = Color(0xFFF6465D)

private fun List<NativeCandle>.closedBars() = dropLast(1).map { Bar(it.openedAt, it.open, it.high, it.low, it.close, it.volume) }

@Composable
fun SpecialistSquadSection() {
    val api = remember { TradeApiClient() }
    var symbol by rememberSaveable { mutableStateOf(TradeRules.PORTFOLIO_SYMBOLS.first()) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var readings by remember { mutableStateOf<List<Reading>>(emptyList()) }
    var status by remember { mutableStateOf("Reading the market…") }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, symbol) {
        readings = emptyList()
        status = "Reading the market…"
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                suspend fun bars(s: String, interval: String) = runCatching { api.candles(s, interval).closedBars() }.getOrDefault(emptyList())
                val own = bars(symbol, "15m")
                val spot = runCatching { api.spot() }
                readings = SpecialistSquad.read(
                    own, bars(symbol, "1H"), runCatching { api.quote(symbol) }.getOrNull(), symbol,
                    spot.getOrNull()?.first.orEmpty(), System.currentTimeMillis(),
                    spot.getOrNull()?.second ?: spot.exceptionOrNull()?.message
                )
                status = if (own.isEmpty()) "Market data unavailable. Retrying in 30 seconds." else "15m closed candles, refreshed every 30 seconds"
                delay(30_000)
            }
        }
    }
    val pulse by rememberInfiniteTransition(label = "squad").animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse"
    )
    Section("Specialist analysts · 16") {
        Text("Advisory readings. They do not place orders; the six portfolio agents do.", fontSize = 12.sp, color = Muted)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TradeRules.PORTFOLIO_SYMBOLS.forEach { s -> Action(s, if (s == symbol) Accent else Muted, true) { symbol = s } }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "LONG", "SHORT", "VETO").forEach { f ->
                Action(if (f == "All") f else "$f ${readings.count { it.lean.name == f }}", if (f == filter) Accent else Muted, true) { filter = f }
            }
        }
        Text(status, fontSize = 11.sp, color = Muted)
        val shown = readings.filter { filter == "All" || it.lean.name == filter }
        if (readings.isNotEmpty() && shown.isEmpty()) Text("No analyst reads $filter right now.", fontSize = 12.sp, color = Muted)
        shown.forEach { r ->
            val color = when (r.lean) { Lean.LONG -> Positive; Lean.SHORT -> Negative; Lean.VETO -> Accent; else -> Muted }
            val active = r.lean == Lean.LONG || r.lean == Lean.SHORT || r.lean == Lean.VETO
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(10.dp).alpha(if (active) pulse else 1f).background(color, CircleShape))
                Column(Modifier.weight(1f)) {
                    Text("${r.name} · ${r.role}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(r.note, fontSize = 11.sp, color = Muted)
                }
                Text(r.lean.name.replace('_', ' '), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = color)
            }
        }
    }
}
