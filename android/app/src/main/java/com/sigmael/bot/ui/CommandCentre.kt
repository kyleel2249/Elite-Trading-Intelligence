package com.sigmael.bot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sigmael.bot.data.NativeDashboard
import com.sigmael.bot.data.WorkerApiClient
import java.util.Locale

private val NativePanel = Color(0xFF12161C)
private val NativeAccent = Color(0xFF22D3EE)
private val NativeMuted = Color(0xFF8B94A3)

/** Native-only replacement for the embedded web terminal. */
@Composable
fun CommandCentre(
    modifier: Modifier = Modifier,
    path: String = "/terminal?view=command",
    tab: String? = null,
    onTab: (String) -> Unit = {},
) {
    var dashboard by remember { mutableStateOf<NativeDashboard?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path, tab) {
        val result = runCatching { WorkerApiClient().loadDashboard("BTCUSDT") }
        result.onSuccess { dashboard = it; failure = null }
            .onFailure { failure = it.message ?: "Worker data unavailable" }
    }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when {
            path == "/" -> NativeAssetsScreen(dashboard, failure)
            path.contains("trading-coach") || path.contains("intel") -> NativeIntelScreen(dashboard, failure)
            else -> NativeDeskModule(tab ?: "positions", dashboard, failure)
        }
    }
}

@Composable
private fun NativeAssetsScreen(data: NativeDashboard?, failure: String?) {
    NativeHeading("ASSETS", "Markets & asset universe", "Native Kotlin market view · read-only public market data")
    val ticker = data?.ticker
    NativeCard("BTC perpetual · ${ticker?.provider?.uppercase(Locale.US) ?: "NO FEED"}") {
        Text(ticker?.let { String.format(Locale.US, "%,.2f  %+.2f%%", it.lastPrice, it.priceChangePercent) } ?: failure ?: "Waiting for verified quote…",
            color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        if (ticker != null) {
            Text("24h high ${String.format(Locale.US, "%,.2f", ticker.highPrice)}  ·  low ${String.format(Locale.US, "%,.2f", ticker.lowPrice)}", color = NativeMuted, fontSize = 12.sp)
            Text("24h volume ${String.format(Locale.US, "%,.3f", ticker.volume)}", color = NativeMuted, fontSize = 12.sp)
        }
        if (!data?.candles.isNullOrEmpty()) MarketSparkline(data!!.candles)
    }
    NativeCard("Supported asset classes") {
        listOf("Crypto spot & perpetual futures", "Forex pairs / FX derivatives", "Commodity-linked contracts", "Indices and other broker instruments").forEach {
            Text("•  $it", color = Color.White, fontSize = 13.sp)
        }
        Text("Availability and order routing depend on the connected venue, instrument catalogue and account permissions.", color = NativeMuted, fontSize = 11.sp)
    }
    NativeCard("Market data providers") {
        Text(data?.providers?.takeIf { it.isNotEmpty() }?.joinToString("\n") {
            it.id + " · " + (it.lastStatus?.toString() ?: "not checked") + (it.lastError?.let { err -> " · $err" } ?: "")
        } ?: failure ?: "Provider registry is loading.", color = Color.White, fontSize = 12.sp)
    }
    data?.warnings?.takeIf { it.isNotEmpty() }?.let { warnings -> NativeCard("Data quality") { Text(warnings.joinToString("\n"), color = NativeMuted, fontSize = 12.sp) } }
}

@Composable
private fun NativeIntelScreen(data: NativeDashboard?, failure: String?) {
    NativeHeading("INTELLIGENCE", "Market intelligence", "Deterministic research and council output · no LLM dependency")
    val council = data?.council
    NativeCard("Council decision · ${council?.action ?: "UNAVAILABLE"}") {
        Text(council?.let { "Heuristic score ${(it.confidence * 100).toInt()}% · ${it.generatedAt ?: "latest response"}" }
            ?: failure ?: "Waiting for council response.", color = NativeAccent, fontWeight = FontWeight.Bold)
        council?.vetoedBy?.let { Text("Veto: $it", color = Color(0xFFF59E0B), fontSize = 12.sp) }
        council?.rationale?.forEach { Text("•  $it", color = Color.White, fontSize = 12.sp) }
    }
    NativeCard("Agent reports") {
        Text(council?.reports?.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "No agent reports available.", color = Color.White, fontSize = 12.sp)
    }
    NativeCard("Multi-timeframe market data") {
        Text("4H / 1H / 15M / 5M candle sets are retrieved through the typed Worker API. Strategy outputs are research only until the server execution gateway independently approves an order.", color = NativeMuted, fontSize = 12.sp)
        Text("Loaded candles: ${data?.candles?.size ?: 0} · 4H: ${data?.timeframeCandles?.get("4h")?.size ?: 0} · 1H: ${data?.timeframeCandles?.get("1h")?.size ?: 0} · 5M: ${data?.timeframeCandles?.get("5m")?.size ?: 0}", color = NativeAccent, fontSize = 12.sp)
    }
    val memory = data?.agentMemory
    NativeCard("Decision memory") {
        Text(memory?.let {
            if (!it.durable) "Durable memory is not configured; no persistent history is claimed."
            else "Records ${it.total} · BUY ${it.buy} · SELL ${it.sell} · NO TRADE ${it.noTrade} · Executed paper ${it.executedPaper}"
        } ?: "Memory summary unavailable.", color = Color.White, fontSize = 12.sp)
    }
}

@Composable
private fun NativeDeskModule(tab: String, data: NativeDashboard?, failure: String?) {
    val selected = tab.lowercase(Locale.US)
    NativeHeading("TRADE · ${selected.uppercase(Locale.US)}", when (selected) {
        "positions" -> "Open positions"
        "orders" -> "Orders & execution"
        "bots" -> "Agent control"
        else -> "Execution activity"
    }, "Native Android workspace · server-authoritative account and execution controls")
    when (selected) {
        "bots" -> {
            AgentMotionScene(active = true)
            NativeCard("Agent activity") {
                Text("The agent council and autopilot execute on the Worker. Configure selected styles, setup families and signal strategies in Desk → Orders → New order → Auto-trade agents.", color = Color.White, fontSize = 12.sp)
                Text("Roster: ${data?.agents?.size ?: 0} · ${failure ?: "Worker data is read-only on this screen"}", color = NativeMuted, fontSize = 11.sp)
            }
        }
        "positions" -> NativeCard("Account positions") {
            Text("Positions are not inferred from public market data. Open the native order workspace to refresh the connected account view; exchange credentials remain server-side.", color = Color.White, fontSize = 13.sp)
            Text(failure ?: "Account-specific position snapshot is not part of the public dashboard payload.", color = NativeMuted, fontSize = 11.sp)
        }
        "orders" -> NativeCard("Order book") {
            Text("Use the native New order form to review and submit an order. The Worker validates venue rules, instrument availability and risk before forwarding an approved request.", color = Color.White, fontSize = 13.sp)
        }
        else -> NativeCard("Execution log") {
            Text("Only server-confirmed execution events should be shown here. Public market and council snapshots are not treated as fills.", color = Color.White, fontSize = 13.sp)
            Text(failure ?: "No execution-log records were returned in the public dashboard response.", color = NativeMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun NativeHeading(eyebrow: String, title: String, subtitle: String) {
    Text(eyebrow, color = NativeAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
    Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Text(subtitle, color = NativeMuted, fontSize = 12.sp)
}

@Composable
private fun NativeCard(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = NativePanel)) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            content()
        }
    }
}
