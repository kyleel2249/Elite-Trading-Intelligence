package com.sigmael.bot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val Ink = Color(0xFF07111F)
private val Panel = Color(0xFF101E30)
private val PanelRaised = Color(0xFF16283D)
private val Muted = Color(0xFF91A5BC)
private val Accent = Color(0xFFFFC857)
private val Positive = Color(0xFF49D6A2)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { FirebaseApp.initializeApp(this) }
        runCatching {
            FirebaseAnalytics.getInstance(this).logEvent(FirebaseAnalytics.Event.APP_OPEN, Bundle().apply {
                putString(FirebaseAnalytics.Param.SOURCE, "sigmael_native_android")
            })
        }
        window.statusBarColor = android.graphics.Color.rgb(7, 17, 31)
        window.navigationBarColor = android.graphics.Color.rgb(7, 17, 31)
        setContent { SigmaelApp() }
    }
}

private data class ConnectionState(val connected: Boolean, val detail: String)

private suspend fun checkWorker(): ConnectionState = withContext(Dispatchers.IO) {
    val endpoint = BuildConfig.WEB_APP_URL.trimEnd('/') + "/api/agents/providers"
    var connection: HttpURLConnection? = null
    try {
        connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Accept", "application/json")
            instanceFollowRedirects = false
        }
        val status = connection.responseCode
        if (status in 200..299) ConnectionState(true, "Worker API responding · HTTP $status")
        else ConnectionState(false, "Worker API returned HTTP $status")
    } catch (error: Exception) {
        ConnectionState(false, error.message?.take(100) ?: "Connection unavailable")
    } finally {
        connection?.disconnect()
    }
}

private enum class Destination(val label: String, val glyph: String) {
    HOME("Home", "⌂"), TRADE("Trade", "↗"), AGENTS("Agents", "◎"), REPORTS("Reports", "▤")
}

@Composable
private fun SigmaelApp() {
    var selected by remember { mutableStateOf(Destination.HOME) }
    var connection by remember { mutableStateOf(ConnectionState(false, "Checking Worker API…")) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun refresh() {
        if (checking) return
        checking = true
        scope.launch {
            connection = checkWorker()
            checking = false
        }
    }
    LaunchedEffect(Unit) { refresh() }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, secondary = Positive, background = Ink, surface = Panel,
        onPrimary = Ink, onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(
            containerColor = Ink,
            topBar = { NativeTopBar(connection) { refresh() } },
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = Color.White) {
                    Destination.entries.forEach { destination ->
                        NavigationBarItem(
                            selected = selected == destination,
                            onClick = { selected = destination },
                            icon = { Text(destination.glyph, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
                            label = { Text(destination.label, fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Accent, selectedTextColor = Accent,
                                indicatorColor = PanelRaised, unselectedIconColor = Muted,
                                unselectedTextColor = Muted
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp)) {
                when (selected) {
                    Destination.HOME -> HomeScreen(connection, checking) { refresh() }
                    Destination.TRADE -> TradeScreen()
                    Destination.AGENTS -> AgentsScreen(connection)
                    Destination.REPORTS -> ReportsScreen()
                }
            }
        }
    }
}

@Composable
private fun NativeTopBar(connection: ConnectionState, onRefresh: () -> Unit) {
    Surface(color = Ink, shadowElevation = 0.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("SIGMAEL", fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp, color = Color.White)
                Text("ELITE TRADING INTELLIGENCE", fontSize = 9.sp, letterSpacing = 1.2.sp, color = Muted)
            }
            Surface(color = if (connection.connected) Color(0xFF12382F) else PanelRaised, shape = CircleShape) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(Modifier.width(6.dp).height(6.dp), shape = CircleShape, color = if (connection.connected) Positive else Accent) {}
                    Spacer(Modifier.width(7.dp))
                    Text(if (connection.connected) "ONLINE" else "CHECK", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onRefresh, colors = ButtonDefaults.buttonColors(containerColor = PanelRaised, contentColor = Accent), contentPadding = ButtonDefaults.ContentPadding) {
                Text("↻", fontSize = 17.sp)
            }
        }
    }
}

@Composable
private fun HomeScreen(connection: ConnectionState, checking: Boolean, onRefresh: () -> Unit) {
    Eyebrow("OVERVIEW")
    Text("Your trading command centre", fontSize = 25.sp, fontWeight = FontWeight.Bold, color = Color.White)
    Spacer(Modifier.height(6.dp))
    Text("Native Android experience · live service connectivity", fontSize = 13.sp, color = Muted)
    Spacer(Modifier.height(20.dp))
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("SYSTEM CONNECTION", fontSize = 11.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold, color = Muted)
                Spacer(Modifier.weight(1f))
                Text(if (connection.connected) "CONNECTED" else "NOT VERIFIED", color = if (connection.connected) Positive else Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(13.dp))
            Text(connection.detail, fontSize = 14.sp, color = Color.White)
            Spacer(Modifier.height(14.dp))
            Button(onClick = onRefresh, enabled = !checking, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)) {
                Text(if (checking) "Checking…" else "Refresh connection", fontWeight = FontWeight.Bold)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MetricCard("TRADING MODE", "Server governed", "Execution permissions remain on the backend", Modifier.weight(1f))
        MetricCard("APP TYPE", "Native Kotlin", "Jetpack Compose interface", Modifier.weight(1f))
    }
    Spacer(Modifier.height(12.dp))
    InfoCard("Security first", "Exchange credentials and execution secrets are not stored in this Android app. Authenticated trading actions remain subject to server-side identity, risk, audit and exchange validation.")
    Spacer(Modifier.height(12.dp))
    InfoCard("Next modules", "Portfolio, positions, orders, agent decisions and reports will be connected through authenticated API contracts as those contracts are migrated and verified.")
}

@Composable
private fun TradeScreen() {
    Eyebrow("TRADING")
    Text("Trade workspace", fontSize = 25.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text("Native trading workspace foundation", color = Muted, fontSize = 13.sp)
    Spacer(Modifier.height(18.dp))
    InfoCard("Execution gateway protected", "This screen does not submit orders or hold broker keys. Order entry will only be enabled after the native client has a verified authenticated session and the existing server-side execution gates.")
    Spacer(Modifier.height(12.dp))
    InfoCard("Market data", "Market snapshots and instrument-specific data will be displayed here from verified exchange adapters. No synthetic prices or placeholder P/L are shown as live data.")
}

@Composable
private fun AgentsScreen(connection: ConnectionState) {
    Eyebrow("INTELLIGENCE")
    Text("Agent council", fontSize = 25.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text("Multi-agent analysis and oversight", color = Muted, fontSize = 13.sp)
    Spacer(Modifier.height(18.dp))
    InfoCard("API availability", if (connection.connected) "The Worker provider endpoint is responding. Agent roster and decision data require their own validated API mapping." else "Agent data is not displayed until the Worker API connection is available.")
    Spacer(Modifier.height(12.dp))
    InfoCard("Decision governance", "Agent recommendations remain analytical. The backend Commander and Risk Manager remain authoritative for execution approval.")
}

@Composable
private fun ReportsScreen() {
    Eyebrow("PERFORMANCE")
    Text("Reports & history", fontSize = 25.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text("Performance reporting workspace", color = Muted, fontSize = 13.sp)
    Spacer(Modifier.height(18.dp))
    InfoCard("Verified reporting only", "Reports, fills, realised P/L and portfolio history will be rendered from authenticated server responses. The app will not fabricate performance figures when data is unavailable.")
}

@Composable
private fun MetricCard(title: String, value: String, detail: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(15.dp)) {
            Text(title, fontSize = 9.sp, letterSpacing = .8.sp, color = Muted, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Accent)
            Spacer(Modifier.height(6.dp))
            Text(detail, fontSize = 11.sp, color = Muted, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(17.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(7.dp))
            Text(body, fontSize = 13.sp, lineHeight = 19.sp, color = Muted)
        }
    }
}

@Composable
private fun Eyebrow(text: String) {
    Text(text, fontSize = 10.sp, letterSpacing = 1.8.sp, color = Accent, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
}
