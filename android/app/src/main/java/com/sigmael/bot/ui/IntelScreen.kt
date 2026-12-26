package com.sigmael.bot.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sigmael.bot.domain.TradeRules
import com.sigmael.bot.domain.intel.Exposure
import com.sigmael.bot.domain.intel.IntelFeed
import com.sigmael.bot.domain.intel.IntelReport
import com.sigmael.bot.domain.intel.IntelSection
import com.sigmael.bot.domain.intel.IntelligenceSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val Panel = Color(0xFF12161C)
private val Muted = Color(0xFF8B94A3)
private val Accent = Color(0xFF22D3EE)
private val Positive = Color(0xFF0ECB81)
private val Warning = Color(0xFFF59E0B)

private const val REFRESH_MS = 30_000L

private fun utc(at: Long): String =
    if (at <= 0L) "Not yet" else SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(at)) + " UTC"

/** Institutional Intel: read-only analysis of the pair selected on the Trade desk, refreshed while visible. */
@Composable
fun IntelScreen(state: TradeDeskState, modifier: Modifier = Modifier) {
    val symbol = state.active
    val context = LocalContext.current
    val feed = remember { IntelFeed() }
    var snapshot by remember(symbol) { mutableStateOf<IntelligenceSnapshot?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var problem by remember(symbol) { mutableStateOf<String?>(null) }
    var lastAttempt by remember(symbol) { mutableStateOf(0L) }
    var tick by remember { mutableStateOf(0) }

    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle, symbol, tick) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                fetching = true
                lastAttempt = System.currentTimeMillis()
                try {
                    // Null, not empty, when the account cannot be read.
                    val exposures = if (!state.phone.hasKeys) null else try {
                        state.phone.positions().map { Exposure(it.symbol, it.long, it.size * (if (it.mark > 0) it.mark else it.entry)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    snapshot = withContext(Dispatchers.IO) { feed.analyse(symbol, TradeRules.PORTFOLIO_SYMBOLS - symbol, exposures) }
                    problem = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = "Intel refresh failed: ${e.message ?: e.javaClass.simpleName}. Retrying automatically."
                } finally {
                    fetching = false
                }
                delay(REFRESH_MS)
            }
        }
    }

    val current = snapshot
    val status = when {
        fetching && current == null -> "FETCHING"
        problem != null -> if (current == null) "ERROR" else "STALE"
        current != null -> "LIVE"
        else -> "STARTING"
    }
    LazyColumn(modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 12.dp)) {
                Text("INSTITUTIONAL INTELLIGENCE", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("$symbol • Bitget • $status", color = if (status == "LIVE") Positive else if (status == "ERROR" || status == "STALE") Warning else Accent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TradeRules.PORTFOLIO_SYMBOLS.forEach { pair ->
                        FilterChip(selected = pair == symbol, onClick = { state.select(pair) }, label = { Text(pair.removeSuffix("USDT"), fontSize = 11.sp) })
                    }
                }
                problem?.let { Text(it, color = Warning, fontSize = 12.sp) }
                Text("Refresh interval: 30 seconds • Candles: ${current?.candles ?: 0} • Peer feeds: ${current?.peers ?: 0}", color = Muted, fontSize = 11.sp)
                Text("Last attempt: ${utc(lastAttempt)}", color = Muted, fontSize = 11.sp)
                Text("Analysis snapshot: ${utc(current?.updatedAt ?: 0L)}", color = Muted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { tick++ }, enabled = !fetching) { Text(if (fetching) "REFRESHING…" else "REFRESH INTELLIGENCE") }
                    OutlinedButton(enabled = current != null, onClick = {
                        current?.let {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, "Sigmael Intel ${it.symbol}")
                                .putExtra(Intent.EXTRA_TEXT, IntelReport.text(it) + "\n\nSnapshot: " + utc(it.updatedAt))
                            context.startActivity(Intent.createChooser(send, "Share Intel report"))
                        }
                    }) { Text("SHARE") }
                }
            }
        }
        items(current?.let(IntelReport::sections).orEmpty()) { SectionCard(it) }
    }
}

@Composable
private fun SectionCard(section: IntelSection) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(section.title, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        section.lines.forEach { Text(it, color = Color.White, fontSize = 12.sp) }
    }
}
