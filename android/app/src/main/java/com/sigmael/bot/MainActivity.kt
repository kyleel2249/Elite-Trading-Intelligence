package com.sigmael.bot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.sigmael.bot.data.ApiConnectivity
import com.sigmael.bot.data.WorkerApiClient
import com.sigmael.bot.data.NativeDashboard
import com.sigmael.bot.data.NativeMarketTicker
import com.sigmael.bot.domain.MarketBar
import com.sigmael.bot.domain.BacktestConfig
import com.sigmael.bot.domain.BacktestEngine
import com.sigmael.bot.domain.MarketSnapshot
import com.sigmael.bot.domain.MultiTimeframeEngine
import com.sigmael.bot.domain.WalkForwardConfig
import com.sigmael.bot.domain.WalkForwardEngine
import com.sigmael.bot.domain.ResearchRiskAnalytics
import com.sigmael.bot.domain.TechnicalSignalEngine
import com.sigmael.bot.ui.AlertsState
import com.sigmael.bot.ui.AssetsScreen
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.sigmael.bot.ui.SigmaAssetsPage
import com.sigmael.bot.ui.SigmaAgentsPage
import com.sigmael.bot.ui.IntelScreen
import com.sigmael.bot.ui.BottomBar
import com.sigmael.bot.ui.NavButton
import com.sigmael.bot.ui.PhoneDirectSection
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import com.sigmael.bot.ui.MarketSparkline
import com.sigmael.bot.ui.CommandCentre
import com.sigmael.bot.ui.TradeDesk
import com.sigmael.bot.ui.TradeDeskState
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val Ink = Color(0xFF07090C)
private val Panel = Color(0xFF12161C)
private val PanelRaised = Color(0xFF1A2029)
private val Muted = Color(0xFF8B94A3)
private val Accent = Color(0xFF22D3EE)
private val Positive = Color(0xFF0ECB81)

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
        com.scalper.bot.AppGraph.init(applicationContext)
        setContent { SigmaelApp() }
    }
}

private val workerApi = WorkerApiClient()

private enum class TradeTab(val label: String) {
    POSITIONS("Positions"), ORDERS("Orders"), BOTS("Bots"), LOGS("Logs");
    val wire = label.lowercase()
}

private enum class Destination(val label: String, val icon: Int) {
    MARKET("Market", R.drawable.ic_nav_market), TRADE("Trade", R.drawable.ic_nav_trade), AGENTS("Agents", R.drawable.ic_nav_agents),
    ASSETS("Assets", R.drawable.ic_nav_assets), INTEL("Intel", R.drawable.ic_nav_intel), DESK("Desk", R.drawable.ic_nav_desk)
}

@Composable
private fun SigmaelApp() {
    var selected by rememberSaveable { mutableStateOf(Destination.MARKET) }
    var connection by remember { mutableStateOf(ApiConnectivity(false, "Checking Worker API…")) }
    var dashboard by remember { mutableStateOf<NativeDashboard?>(null) }
    var selectedSymbol by rememberSaveable { mutableStateOf("XAUUSDT") }
    var checking by remember { mutableStateOf(false) }
    var refreshSequence by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val tradeDesk = remember { TradeDeskState(context, scope) }
    LaunchedEffect(tradeDesk.active) { selectedSymbol = tradeDesk.active }
    val alerts = remember { AlertsState(context) }
    var showAlerts by rememberSaveable { mutableStateOf(false) }

    var updateLabel by remember { mutableStateOf("Update") }
    fun startUpdate() {
        if (updateLabel != "Update") return
        scope.launch { updateApp(context) { updateLabel = it } }
    }

    fun refresh(symbol: String = selectedSymbol, force: Boolean = false) {
        if (checking && !force) return
        val requestId = ++refreshSequence
        checking = true
        scope.launch {
            val result = runCatching { workerApi.loadDashboard(symbol) }
            if (requestId == refreshSequence) {
                result.onSuccess { loaded ->
                    dashboard = loaded
                    val available = loaded.ticker != null || loaded.providers.isNotEmpty()
                    connection = ApiConnectivity(available, if (available) "Live public market and agent services responding" else loaded.warnings.firstOrNull() ?: "Worker API did not return verified data")
                }.onFailure { error ->
                    connection = ApiConnectivity(false, error.message?.take(120) ?: "Worker API unavailable")
                }
                checking = false
            }
        }
    }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33) (context as? android.app.Activity)?.requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
        TradeAlerts.schedule(context.applicationContext)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, selectedSymbol) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            refresh(selectedSymbol, force = true)
            while (isActive) {
                runCatching { TradeAlerts.check(context.applicationContext) }
                alerts.refresh()
                delay(30_000)
                refresh(selectedSymbol)
            }
        }
    }

    var tradeTab by rememberSaveable { mutableStateOf(TradeTab.ORDERS) }
    var newOrder by rememberSaveable { mutableStateOf(true) }
    var intelPage by rememberSaveable { mutableStateOf(0) }
    var assetsPage by rememberSaveable { mutableStateOf(0) }
    var agentsPage by rememberSaveable { mutableStateOf(0) }
    var vaultEdits by remember { mutableStateOf(0) }
    LaunchedEffect(selected, assetsPage, tradeTab, vaultEdits) {
        val changed = withContext(Dispatchers.IO) { runCatching { syncBitgetKeys(tradeDesk.phone) }.getOrDefault(false) }
        if (changed) tradeDesk.refreshPhone()
    }
    var deskPage by rememberSaveable { mutableStateOf(0) }
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    BackHandler(enabled = selected != Destination.MARKET) { selected = Destination.MARKET }
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, secondary = Positive, background = Ink, surface = Panel,
        onPrimary = Ink, onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(
            containerColor = Ink,
            topBar = { NativeTopBar(connection, onRefresh = { refresh(selectedSymbol) }, updateLabel = updateLabel, onUpdate = { startUpdate() }, unread = alerts.unread, onAlerts = { showAlerts = true }) },
            bottomBar = {
                // Hidden while typing so the keyboard does not push the buttons over the fields.
                if (!keyboardOpen) BottomBar(Destination.entries.map { NavButton(it.label, it.icon) }, selected.ordinal) { selected = Destination.entries[it] }
            }
        ) { padding ->
            if (showAlerts) alerts.Dialog { showAlerts = false }
            val page = Modifier.fillMaxSize().padding(padding).then(if (keyboardOpen) Modifier.imePadding() else Modifier)
            androidx.compose.runtime.key(selected) {
                when (selected) {
                    Destination.MARKET -> ScrollPage(page) { HomeScreen(connection, checking, dashboard, selectedSymbol, onSelectPortfolio = { symbol -> selectedSymbol = symbol; tradeDesk.select(symbol) }) }
                    Destination.TRADE -> Column(page) {
                        TradeTabs(tradeTab) { tradeTab = it }
                        if (tradeTab == TradeTab.ORDERS) OrdersSwitch(newOrder) { newOrder = it }
                        if (tradeTab == TradeTab.ORDERS && newOrder) {
                            ScrollPage(Modifier.fillMaxWidth().weight(1f)) {
                                TradeDesk(tradeDesk) { name ->
                                    TradeTab.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { tradeTab = it; newOrder = false }
                                }
                            }
                        } else {
                            CommandCentre(Modifier.fillMaxWidth().weight(1f), tab = tradeTab.wire) { shown ->
                                TradeTab.entries.firstOrNull { it.wire == shown }?.let { tradeTab = it }
                            }
                        }
                    }
                    Destination.AGENTS -> Column(page) {
                        Sections(listOf("Agents", "Sigmael agents"), agentsPage) { agentsPage = it }
                        if (agentsPage == 0) SigmaAgentsPage(Modifier.fillMaxWidth().weight(1f))
                        else ScrollPage(Modifier.fillMaxWidth().weight(1f)) { AgentsScreen(connection, dashboard) }
                    }
                    Destination.ASSETS -> Column(page) {
                        Sections(listOf("Assets", "Holdings", "Paper wallet", "On-chain", "Phone"), assetsPage) { assetsPage = it }
                        when (assetsPage) {
                            0, 1 -> {
                                val openTrade = { tradeTab = TradeTab.POSITIONS; newOrder = false; selected = Destination.TRADE }
                                if (assetsPage == 0) SigmaAssetsPage(updateLabel, onUpdate = { startUpdate() }, onOpenTrade = openTrade, onVaultClosed = { vaultEdits++ }, modifier = Modifier.fillMaxWidth().weight(1f))
                                else AssetsScreen(tradeDesk, updateLabel, onUpdate = { startUpdate() }, onOpenTrade = { symbol -> tradeDesk.select(symbol); openTrade() }, modifier = Modifier.fillMaxWidth().weight(1f))
                            }
                            4 -> ScrollPage(Modifier.fillMaxWidth().weight(1f)) { PhoneDirectSection(tradeDesk) }
                            else -> WebPage(Modifier.fillMaxWidth().weight(1f), if (assetsPage == 3) "/wallet/chain" else "/wallet")
                        }
                    }
                    Destination.INTEL -> Column(page) {
                        Sections(listOf("Institutional", "Intelligence", "Session PDFs"), intelPage) { intelPage = it }
                        if (intelPage == 0) IntelScreen(tradeDesk, Modifier.fillMaxWidth().weight(1f))
                        else WebPage(Modifier.fillMaxWidth().weight(1f), if (intelPage == 2) "/trade-reports" else "/trade-intelligence")
                    }
                    Destination.DESK -> Column(page) {
                        Sections(listOf("Order desk", "Research", "Command"), deskPage) { deskPage = it }
                        when (deskPage) {
                            0 -> ScrollPage(Modifier.fillMaxWidth().weight(1f)) { TradeDesk(tradeDesk) }
                            1 -> ScrollPage(Modifier.fillMaxWidth().weight(1f)) { ReportsScreen(dashboard) }
                            else -> WebPage(Modifier.fillMaxWidth().weight(1f), "/command")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScrollPage(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp), content = content)
}

/** A page of the website; a new path gets a new WebView. */
@Composable
private fun WebPage(modifier: Modifier, path: String) {
    androidx.compose.runtime.key(path) { CommandCentre(modifier, path) }
}

@Composable
private fun Sections(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    TabRow(selectedTabIndex = selected, containerColor = Ink, contentColor = Accent) {
        labels.forEachIndexed { index, label ->
            Tab(
                selected = index == selected, onClick = { onSelect(index) },
                selectedContentColor = Accent, unselectedContentColor = Muted,
                text = { Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
            )
        }
    }
}

@Composable
private fun NativeTopBar(connection: ApiConnectivity, onRefresh: () -> Unit, updateLabel: String, onUpdate: () -> Unit, unread: Int, onAlerts: () -> Unit) {
    val compact = PaddingValues(horizontal = 8.dp)
    Surface(color = Ink, shadowElevation = 0.dp) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SIGMAEL", fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(7.dp))
                    val state = if (connection.connected) "Online" else "Checking connection"
                    Surface(Modifier.width(8.dp).height(8.dp).semantics { contentDescription = state }, shape = CircleShape, color = if (connection.connected) Positive else Color(0xFFF59E0B)) {}
                }
                Text("ELITE TRADING INTELLIGENCE", fontSize = 9.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onAlerts, contentPadding = compact) {
                Text(if (unread > 0) "Alerts (" + (if (unread > 99) "99+" else unread.toString()) + ")" else "Alerts", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Accent, maxLines = 1)
            }
            TextButton(onClick = onUpdate, contentPadding = compact) {
                Text(updateLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Accent, maxLines = 1)
            }
            TextButton(onClick = onRefresh, contentPadding = compact, modifier = Modifier.semantics { contentDescription = "Refresh" }) {
                Text("↻", fontSize = 18.sp, color = Accent)
            }
        }
    }
}

@Composable
private fun HomeScreen(connection: ApiConnectivity, checking: Boolean, dashboard: NativeDashboard?, selectedSymbol: String, onSelectPortfolio: (String) -> Unit) {
    Eyebrow("OVERVIEW")
    Text("Your trading command centre", fontSize = 25.sp, fontWeight = FontWeight.Bold, color = Color.White)
    Spacer(Modifier.height(6.dp))
    Text("Native Kotlin · live public market data · server-governed execution", fontSize = 13.sp, color = Muted)
    Spacer(Modifier.height(18.dp))
    MarketPanel(dashboard)
    Spacer(Modifier.height(12.dp))
    PortfolioQuotes(dashboard?.portfolioTickers.orEmpty(), selectedSymbol, onSelectPortfolio)
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MetricCard("AGENT COUNCIL", dashboard?.agents?.size?.toString() ?: "—", "Server agent roster", Modifier.weight(1f))
        MetricCard("DATA PROVIDERS", dashboard?.providers?.size?.toString() ?: "—", "Market adapters", Modifier.weight(1f))
    }
    Spacer(Modifier.height(12.dp))
    InfoCard("SYSTEM CONNECTION", connection.detail + if (checking) " · refreshing" else "")
    Spacer(Modifier.height(12.dp))
    InfoCard("Execution authority", "New orders are assigned to one of the six portfolio roles. Every order and agent run passes the Worker's independent risk and execution gates; exchange keys never leave the server.")
    dashboard?.warnings?.takeIf { it.isNotEmpty() }?.let { InfoCard("Data quality notices", it.joinToString("\n")) }
}

@Composable
private fun PortfolioQuotes(quotes: List<NativeMarketTicker>, selectedSymbol: String, onSelect: (String) -> Unit) {
    val labels = listOf("XAUUSDT" to "GOLD", "GBPUSDUSDT" to "GBP", "EURUSDUSDT" to "EUR")
    val bySymbol = quotes.associateBy { it.symbol }
    Eyebrow("ACTIVE PORTFOLIOS · SELECT TO ANALYSE")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 300.dp).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            labels.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    row.forEach { (symbol, label) ->
                        val quote = bySymbol[symbol]
                        val selected = selectedSymbol == symbol
                        Card(
                            onClick = { onSelect(symbol) },
                            modifier = Modifier.weight(1f),
                            colors = CardDefaults.cardColors(containerColor = if (selected) PanelRaised else Panel),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, color = if (selected) Accent else Muted, fontSize = 11.sp, fontWeight = FontWeight.Black)
                                    Spacer(Modifier.weight(1f))
                                    if (selected) Text("SELECTED", color = Accent, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                                }
                                Spacer(Modifier.height(7.dp))
                                Text(quote?.let { formatPrice(it.lastPrice) } ?: "Feed unavailable", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    quote?.let { String.format(java.util.Locale.US, "%+.2f%%", it.priceChangePercent) } ?: symbol,
                                    color = quote?.let { if (it.priceChangePercent >= 0) Positive else Color(0xFFF6465D) } ?: Muted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(quote?.provider?.replace("_", " ")?.uppercase() ?: "FEED UNAVAILABLE", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun TradeTabs(selected: TradeTab, onSelect: (TradeTab) -> Unit) {
    Column {
        Text("TRADE", Modifier.padding(horizontal = 18.dp), fontSize = 10.sp, letterSpacing = 3.sp, color = Muted, fontWeight = FontWeight.Bold)
        TabRow(selectedTabIndex = selected.ordinal, containerColor = Ink, contentColor = Accent) {
            TradeTab.entries.forEach { tab ->
                Tab(
                    selected = tab == selected, onClick = { onSelect(tab) },
                    selectedContentColor = Accent, unselectedContentColor = Muted,
                    text = { Text(tab.label, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                )
            }
        }
    }
}

@Composable
private fun OrdersSwitch(newOrder: Boolean, onChange: (Boolean) -> Unit) {
    Row {
        TextButton(onClick = { onChange(false) }) { Text("Order book", color = if (newOrder) Muted else Accent) }
        TextButton(onClick = { onChange(true) }) { Text("New order", color = if (newOrder) Accent else Muted) }
    }
}

@Composable
private fun AgentsScreen(connection: ApiConnectivity, dashboard: NativeDashboard?) {
    Eyebrow("INTELLIGENCE")
    Text("Six portfolio agents", fontSize = 25.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text("Live server roster · start or stop auto-trade from Trade → Bots", color = Muted, fontSize = 13.sp)
    Spacer(Modifier.height(16.dp))
    com.sigmael.bot.ui.SpecialistSquadSection()
    Spacer(Modifier.height(16.dp))
    val council = dashboard?.council
    if (council == null) {
        InfoCard("Live council analysis unavailable", dashboard?.warnings?.firstOrNull { it.contains("council", true) } ?: connection.detail)
    } else {
        val actionColor = if (council.action == "BUY") Positive else if (council.action == "SELL") Color(0xFFF6465D) else Color(0xFFF59E0B)
        InfoCard("SERVER COUNCIL · ${council.action}", "Heuristic confidence: ${(council.confidence * 100).toInt()}% · informational only")
        if (council.vetoedBy != null) InfoCard("Risk / governance veto", council.vetoedBy)
        if (council.rationale.isNotEmpty()) InfoCard("Commander rationale", council.rationale.joinToString("\n"))
        
        Text("Confidence is a heuristic score, not a probability of profit. No order is submitted.", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
    }
    val memory = dashboard?.agentMemory
    InfoCard(
        "Persistent agent memory · last 30 days",
        memory?.let {
            if (!it.durable) "Durable D1 memory is not configured. No persistent history is being claimed."
            else "Stored decisions: ${it.total} · BUY/SELL/NO TRADE: ${it.buy}/${it.sell}/${it.noTrade}\n" +
                "Successful executions recorded: ${it.executedPaper} · Average council confidence: ${String.format(java.util.Locale.US, "%.1f%%", it.averageConfidence * 100)}\n" +
                "Latest record: ${it.latestAtMillis?.let { at -> java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at)) } ?: "none"}\n" +
                "Aggregated metadata only; private account details and raw agent messages are not exposed."
        } ?: "Agent memory summary is unavailable. Refresh when the Worker API is reachable."
    )
    Spacer(Modifier.height(10.dp))
    val agents = dashboard?.agents.orEmpty()
    Text("Agent roster · ${agents.size}", color = Accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    if (agents.isEmpty()) InfoCard("Agent roster unavailable", connection.detail)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 300.dp).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            agents.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    row.forEach { agent ->
                        val details = buildString {
                            append(agent.mandate.ifBlank { "No mandate description provided." })
                            if (agent.responsibilities.isNotEmpty()) {
                                append("\n\nResponsibilities\n")
                                append(agent.responsibilities.joinToString("\n") { "• " + it })
                            }
                        }
                        Box(Modifier.weight(1f)) { InfoCard(agent.name.ifBlank { agent.id }, details) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    Spacer(Modifier.height(9.dp))
    InfoCard("Decision governance", "Exactly six portfolio agents can open trades: one long-only day trader and one short-only scalper for each of Gold, GBP and EUR. Shared deterministic analysis, risk, security and audit services are controls, not additional trading agents. Auto-trade is controlled from Trade → Bots.")
}

@Composable
private fun ReportsScreen(dashboard: NativeDashboard?) {
    Eyebrow("PERFORMANCE")
    Text("Reports & data quality", fontSize = 25.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text("Verified service status and local research analytics", color = Muted, fontSize = 13.sp)
    Spacer(Modifier.height(16.dp))
    InfoCard("Market feed", dashboard?.ticker?.let { "Latest " + it.symbol + ": " + formatPrice(it.lastPrice) + " · " + it.provider } ?: "No verified quote is currently available.")
    Spacer(Modifier.height(10.dp))
    InfoCard("Provider health", dashboard?.providers?.joinToString("\n") { it.id + ": " + (it.lastStatus?.toString() ?: "not yet checked") + (it.lastError?.let { err -> " · " + err } ?: "") } ?: "Provider registry has not loaded.")
    val backtestConfig = remember {
        BacktestConfig(
            spreadBpsPerSide = 1.0,
            marketImpactBpsPerSide = 1.0,
            fundingCostBpsPer8h = 2.0,
            assumedFillFraction = 0.75
        )
    }
    val backtest = remember(dashboard?.candles, backtestConfig) {
        runCatching {
            val bars = dashboard?.candles.orEmpty().map { MarketBar(it.openedAt, it.open, it.high, it.low, it.close, it.volume) }
            BacktestEngine.run(bars, backtestConfig)
        }.getOrNull()
    }
    val walkForward = remember(dashboard?.candles) {
        runCatching {
            val bars = dashboard?.candles.orEmpty().map { MarketBar(it.openedAt, it.open, it.high, it.low, it.close, it.volume) }
            WalkForwardEngine.run(bars, WalkForwardConfig(trainingBars = 180, testingBars = 60, stepBars = 60, backtest = backtestConfig))
        }.getOrNull()
    }
    val riskMetrics = remember(backtest?.trades) {
        backtest?.let { ResearchRiskAnalytics.calculate(it.trades) }
    }
    val multiTimeframe = remember(dashboard?.timeframeCandles, dashboard?.receivedAtMillis) {
        runCatching {
            val source = dashboard ?: error("Public market data not loaded")
            fun snapshot(tf: String, maxAge: Long): MarketSnapshot {
                val bars = source.timeframeCandles[tf].orEmpty().map { MarketBar(it.openedAt, it.open, it.high, it.low, it.close, it.volume) }
                return MarketSnapshot(source.ticker?.symbol ?: "XAUUSDT", tf, source.ticker?.provider ?: "bitget",
                    bars, source.receivedAtMillis, maxAge)
            }
            MultiTimeframeEngine.evaluate(
                snapshot("4h", 48L * 60L * 60L * 1000L),
                snapshot("1h", 12L * 60L * 60L * 1000L),
                snapshot("5m", 60L * 60L * 1000L),
                System.currentTimeMillis()
            )
        }.getOrNull()
    }
    Spacer(Modifier.height(10.dp))
    InfoCard(
        "Multi-timeframe confirmation · H4 / H1 / M5",
        multiTimeframe?.let {
            "${it.status} · ${it.direction}\n${it.rationale}\nExecution eligible: no"
        } ?: "Multi-timeframe public candles are unavailable. No directional conclusion is produced."
    )
    Spacer(Modifier.height(10.dp))
    InfoCard(
        "Kotlin historical research backtest",
        backtest?.let {
            "Bars: ${it.barsUsed} · Trades: ${it.trades.size}\n" +
                "Net return: ${String.format(java.util.Locale.US, "%.2f%%", it.totalReturnPct)} · " +
                "Max drawdown: ${String.format(java.util.Locale.US, "%.2f%%", it.maxDrawdownPct)}\n" +
                "Win rate: ${String.format(java.util.Locale.US, "%.1f%%", it.winRatePct)} · " +
                "Profit factor: ${it.profitFactor?.let { pf -> String.format(java.util.Locale.US, "%.2f", pf) } ?: "n/a"}\n" +
                "Assumptions: fees 5 + slippage 2 + spread 1 + impact 1 bps/side; funding reserve 2 bps/8h; 75% fill. Research only."
        } ?: "A minimum history window is required. Backtest results will appear when enough valid public candles are available."
    )
    Spacer(Modifier.height(10.dp))
    InfoCard(
        "Research trade-risk diagnostics",
        riskMetrics?.let {
            "Sample: ${it.tradeCount} trades · Wins/losses: ${it.wins}/${it.losses}\n" +
                "Expectancy: ${String.format(java.util.Locale.US, "%.2f%%", it.expectancyPct)} · " +
                "Max consecutive losses: ${it.maxConsecutiveLosses}\n" +
                "Average win: ${String.format(java.util.Locale.US, "%.2f%%", it.averageWinPct)} · " +
                "Average loss: ${String.format(java.util.Locale.US, "%.2f%%", it.averageLossPct)}"
        } ?: "Risk diagnostics appear after a valid research backtest. These metrics are not portfolio risk approval."
    )
    Spacer(Modifier.height(10.dp))
    InfoCard(
        "Walk-forward out-of-sample research",
        walkForward?.let {
            "Folds: ${it.folds.size} · Net compounded return: ${String.format(java.util.Locale.US, "%.2f%%", it.aggregateReturnPct)}\n" +
                "Max drawdown: ${String.format(java.util.Locale.US, "%.2f%%", it.aggregateMaxDrawdownPct)} · " +
                "Win rate: ${String.format(java.util.Locale.US, "%.1f%%", it.aggregateWinRatePct)}\n" +
                "Fixed parameters; same cost model as backtest. Flat funding reserve and 75% assumed fill; not historical exchange fills."
        } ?: "At least 240 valid 15-minute candles are required for the first evaluation fold."
    )
    Spacer(Modifier.height(10.dp))
    InfoCard("Account data and execution", "This screen shows research only. Balances, positions and orders are under the Trade tab. Live orders are placed from Trade → Orders → New order.")
}

@Composable
private fun MarketPanel(dashboard: NativeDashboard?) {
    val ticker = dashboard?.ticker
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(17.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ticker?.symbol ?: "XAUUSDT", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.Bold)
                    Text("PERPETUAL · LIVE PUBLIC FEED", fontSize = 9.sp, color = Muted, letterSpacing = .8.sp)
                }
                Text(ticker?.provider?.uppercase() ?: "NO FEED", fontSize = 10.sp, color = Accent, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            if (ticker == null) {
                Text("Market quote unavailable", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(dashboard?.warnings?.firstOrNull() ?: "Refresh to request a verified exchange snapshot.", color = Muted, fontSize = 12.sp)
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(formatPrice(ticker.lastPrice), fontSize = 27.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Spacer(Modifier.width(10.dp))
                    Text(String.format(java.util.Locale.US, "%+.2f%%", ticker.priceChangePercent), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (ticker.priceChangePercent >= 0) Positive else Color(0xFFF6465D))
                }
                Spacer(Modifier.height(10.dp))
                if (!dashboard?.candles.isNullOrEmpty()) MarketSparkline(dashboard!!.candles)
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("24h High  " + formatPrice(ticker.highPrice), color = Muted, fontSize = 10.sp)
                    Text("24h Low  " + formatPrice(ticker.lowPrice), color = Muted, fontSize = 10.sp)
                }
                Spacer(Modifier.height(5.dp))
                Text("Volume  " + String.format(java.util.Locale.US, "%.3f", ticker.volume), color = Muted, fontSize = 10.sp)
                val assessment = remember(dashboard?.candles) { TechnicalSignalEngine.assess(dashboard?.candles.orEmpty().map { MarketBar(it.openedAt, it.open, it.high, it.low, it.close, it.volume) }) }
                Spacer(Modifier.height(12.dp))
                Surface(color = PanelRaised, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text("KOTLIN TECHNICAL ASSESSMENT", fontSize = 9.sp, letterSpacing = 1.sp, color = Accent, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(5.dp))
                        Text(assessment.bias.toString() + " · " + assessment.regime.toString(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("RSI " + (assessment.rsi?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—") + " · Heuristic score " + String.format(java.util.Locale.US, "%.0f%%", assessment.confidence * 100), color = Muted, fontSize = 11.sp)
                        Text("Analytical only · not a trade instruction", color = Muted, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

private fun formatPrice(value: Double): String = if (!value.isFinite()) "—" else String.format(java.util.Locale.US, "%,.2f", value)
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
