package com.sigmael.bot.ui

import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Switch
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.sigmael.bot.domain.DeskMode
import com.sigmael.bot.domain.DeskStyle
import com.sigmael.bot.domain.OrderTicket
import com.sigmael.bot.domain.TradeRules
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val Panel = Color(0xFF12161C)
private val Raised = Color(0xFF1A2029)
private val Muted = Color(0xFF8B94A3)
private val Accent = Color(0xFF22D3EE)
private val Positive = Color(0xFF0ECB81)
private val Negative = Color(0xFFF6465D)
private val Ink = Color(0xFF07090C)

private sealed interface Pending {
    data class Order(val ticket: OrderTicket) : Pending
    data class LiveAgents(val action: String) : Pending
}

/** Held above the tabs so a request in flight survives tab changes. Nothing secret is persisted. */
class TradeDeskState(context: Context, private val scope: CoroutineScope, private val api: TradeApiClient = TradeApiClient()) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("trade_desk", Context.MODE_PRIVATE)

    val pairs = mutableStateListOf<String>().apply { addAll(TradeRules.PORTFOLIO_SYMBOLS) }
    var active by mutableStateOf(prefs.getString("active", null)?.takeIf { it in pairs } ?: pairs.first())
        private set
    var styles by mutableStateOf(DeskStyle.entries.toSet())
        private set
    var chartStyle by mutableStateOf(DeskStyle.DAY_TRADING)
        private set
    var leverage by mutableStateOf(prefs.getInt("leverage", 1).coerceAtLeast(1))
        private set
    var marginMode by mutableStateOf(prefs.getString("marginMode", null) ?: "isolated")
        private set
    var range by mutableStateOf<LeverageRange?>(null)
        private set

    // Mode and order entry always start in the safe position.
    var mode by mutableStateOf(DeskMode.DEMO)
        private set
    var orderEntry by mutableStateOf(false)
    var limit by mutableStateOf(false)
    var quantity by mutableStateOf("")
    var limitPrice by mutableStateOf("")
    var takeProfit by mutableStateOf("")
    var message by mutableStateOf("")
        private set
    /** Newest first. Kept on the state holder so it survives switching tabs. */
    val log = mutableStateListOf<String>()
    fun record(line: String?) {
        if (line.isNullOrBlank()) return
        val stamp = java.time.LocalTime.now().withNano(0)
        log.add(0, "$stamp  $line")
        if (log.size > 200) log.removeAt(log.lastIndex)
    }
    var busy by mutableStateOf(false)
        private set
    var price by mutableStateOf<Double?>(null)
        private set
    var candles by mutableStateOf<List<NativeCandle>>(emptyList())
        private set
    var agents by mutableStateOf<AgentStatus?>(null)
        private set
    var agentError by mutableStateOf<String?>(null)
        private set
    private var pending by mutableStateOf<Pending?>(null)
    val phone = PhoneDirect(app)
    var phoneEnabled by mutableStateOf(phone.enabled)
        private set
    var phoneAgents by mutableStateOf(phone.agentsOn)
        private set

    init {
        api.leverage = leverage
        api.marginMode = marginMode
        api.direct = { ticket -> if (phone.enabled) phone.place(ticket, leverage, marginMode).also { AgentService.set(app, true) } else null }
        prefs.edit().putString("pairs", TradeRules.PORTFOLIO_SYMBOLS.joinToString(",")).apply()
    }

    private fun save() {
        prefs.edit().putString("pairs", pairs.joinToString(",")).putString("active", active)
            .putStringSet("styles", styles.map { it.wire }.toSet())
            .putInt("leverage", leverage).putString("marginMode", marginMode).apply()
    }

    /** Running agents follow the selection straight away. */
    private fun sync() {
        if (agents?.enabled != true || styles.isEmpty()) return
        scope.launch {
            try {
                api.sync(pairs.toList(), styles)
                refreshAgents()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Agents were not updated."
            }
        }
    }

    fun chooseLeverage(value: Int) {
        leverage = range?.let { value.coerceIn(it.min, it.max) } ?: value.coerceAtLeast(1)
        api.leverage = leverage
        save()
    }

    fun commitLeverage() = sync()

    fun chooseMargin(value: String) {
        marginMode = value
        api.marginMode = value
        save()
        sync()
    }

    suspend fun refreshRange() {
        val symbol = active
        range = null
        try {
            val next = api.leverageRange(symbol)
            if (symbol == active) range = next
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Bitget still validates the order when its range cannot be read.
        }
    }

    fun changeMode(next: DeskMode) {
        if (next == mode) return
        mode = next
        orderEntry = false
        message = if (next == DeskMode.LIVE) "LIVE uses real money on Bitget USDT futures." else "Demo uses simulated futures orders, fills, fees and positions. No exchange API keys or live funds are used."
    }

    private fun clearMarket() {
        price = null
        candles = emptyList()
    }

    fun select(symbol: String) {
        if (!TradeRules.isAllowedPortfolioSymbol(symbol)) return
        if (symbol == active) return
        active = symbol
        // Prices typed for one pair are meaningless for another.
        limitPrice = ""; takeProfit = ""; quantity = ""
        clearMarket()
        save()
    }

    fun toggleStyle(style: DeskStyle) {
        styles = DeskStyle.entries.toSet()
        chartStyle = style
        candles = emptyList()
        save()
        sync()
    }

    private fun perform(block: suspend () -> String) {
        if (busy) return
        busy = true
        message = "Working…"
        scope.launch {
            message = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Request failed."
            } finally {
                busy = false
            }
        }
    }

    fun review(buy: Boolean) {
        if (busy || !orderEntry) return
        val ticket = OrderTicket(
            active, mode, buy, limit, TradeRules.positive(quantity), TradeRules.positive(limitPrice),
            TradeRules.positive(takeProfit)
        )
        val problem = TradeRules.problem(ticket, price)
        if (problem != null) message = problem else pending = Pending.Order(ticket)
    }

    fun agentsAction(action: String) {
        if (busy) return
        when {
            action != "stop" && styles.isEmpty() -> message = "Choose scalping, day trading or both."
            action != "stop" && mode == DeskMode.LIVE -> pending = Pending.LiveAgents(action)
            else -> sendAgents(action, mode)
        }
    }

    fun refreshPhone() {
        phoneEnabled = phone.enabled
        phoneAgents = phone.agentsOn
        if (phone.needsService) AgentService.set(app, true)
    }

    private fun sendAgents(action: String, sendMode: DeskMode) = perform {
        if (phone.enabled && (sendMode == DeskMode.LIVE || (action == "stop" && phone.agentsOn))) return@perform phoneAgentsAction(action)
        val result = api.autoTrade(action, sendMode, pairs.toList(), styles)
        refreshAgents()
        result
    }

    /** Live agents run on this phone. Server agents are stopped first so two never trade the same account. */
    private suspend fun phoneAgentsAction(action: String): String {
        val stopServer = suspend {
            runCatching { api.autoTrade("stop", DeskMode.LIVE, pairs.toList(), styles) }.isSuccess
        }
        val result = when (action) {
            "stop" -> {
                phone.agentsOn = false
                val server = if (stopServer()) "" else " Server agents could not be reached."
                "Phone agents stopped. Open positions stay open and keep their trailing stop.$server"
            }
            else -> {
                if (!stopServer()) throw com.sigmael.bot.data.TradeException("Server agents could not be stopped, so phone agents were not started.")
                if (action == "start") {
                    phone.agentsOn = true
                    "Phone agents are ON. Keep this phone online: it trades until you press Stop."
                } else DeskStyle.entries.map { phone.runCycle(api, it, leverage, marginMode, once = true) }.joinToString("\n")
            }
        }
        refreshPhone()
        return result
    }

    suspend fun refreshAgents() {
        try {
            val next = api.agentStatus()
            agents = next
            agentError = null
            phoneAgents = phone.agentsOn
            AgentService.set(app, next.enabled || phone.needsService)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            agents = null
            agentError = e.message
        }
    }

    suspend fun refreshMarket(withChart: Boolean) {
        val symbol = active
        val interval = chartStyle.interval
        try {
            val last = api.price(symbol)
            if (symbol == active) price = last
            if (withChart || candles.isEmpty()) {
                val bars = api.candles(symbol, interval)
                if (symbol == active && interval == chartStyle.interval) candles = bars
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (symbol == active) price = null // never show a stale price as live
        }
    }

    @Composable
    fun Dialogs() {
        when (val current = pending) {
            null -> Unit
            is Pending.Order -> AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text(if (current.ticket.mode == DeskMode.LIVE) "Send REAL order?" else "Place simulated Demo order?") },
                text = { Text(current.ticket.summary() + if (current.ticket.mode == DeskMode.LIVE) "\n${leverage}x $marginMode" else "") },
                confirmButton = {
                    TextButton(onClick = { pending = null; perform { api.placeOrder(current.ticket) } }) {
                        Text(if (current.ticket.mode == DeskMode.LIVE) "Send to Bitget Live" else "Simulate Demo order")
                    }
                },
                dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
            )
            is Pending.LiveAgents -> {
                var typed by androidx.compose.runtime.remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { pending = null },
                    title = { Text("Agents will trade REAL money") },
                    text = {
                        Column {
                            Text("Pairs: " + pairs.joinToString(", ") + "\nUp to ${leverage}x $marginMode\nType LIVE to confirm.")
                            OutlinedTextField(typed, { typed = it }, singleLine = true)
                        }
                    },
                    confirmButton = {
                        TextButton(enabled = typed.trim() == "LIVE", onClick = { pending = null; sendAgents(current.action, DeskMode.LIVE) }) { Text("Confirm") }
                    },
                    dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
                )
            }
        }
    }
}

@Composable
fun TradeDesk(state: TradeDeskState, onOpenTab: ((String) -> Unit)? = null) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(state.agents?.enabled) {
        if (state.agents?.enabled == true && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(owner, state.active, state.chartStyle) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var tick = 0
            while (isActive) {
                state.refreshMarket(withChart = tick++ % 3 == 0)
                delay(10_000)
            }
        }
    }
    LaunchedEffect(state.active) { state.refreshRange() }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                state.refreshAgents()
                delay(30_000)
            }
        }
    }

    var top by rememberSaveable { mutableStateOf("Trade") }
    var panel by rememberSaveable { mutableStateOf("Bots") }
    var filter by rememberSaveable { mutableStateOf("") }
    val running = state.agents?.enabled == true
    LaunchedEffect(state.message) { state.record(state.message) }
    LaunchedEffect(state.agents?.text) { state.record(state.agents?.text) }
    LaunchedEffect(state.agentError) { state.record(state.agentError) }
    val assignment = TradeRules.portfolioFor(state.active)!!

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Trade", "AutoBot").forEach { name ->
                TextButton(onClick = { top = name }) {
                    Text(name, color = if (top == name) Color.White else Muted, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(if (running) "AUTO ON" else "AUTO OFF", color = if (running) Positive else Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Switch(checked = running, enabled = !state.busy && state.agents != null, onCheckedChange = { state.agentsAction(if (it) "start" else "stop") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("DEMO", state.mode == DeskMode.DEMO, Modifier.weight(1f)) { state.changeMode(DeskMode.DEMO) }
            Toggle("LIVE", state.mode == DeskMode.LIVE, Modifier.weight(1f), Negative) { state.changeMode(DeskMode.LIVE) }
        }

        Section(state.active + " · Bitget") {
            Text(state.price?.toBigDecimal()?.toPlainString() ?: "Price unavailable", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.pairs.forEach { pair ->
                    val label = when (pair) { "XAUUSDT" -> "GOLD"; "GBPUSDUSDT" -> "GBP"; else -> "EUR" }
                    Toggle(label, pair == state.active) { state.select(pair) }
                }
            }
            Text("USDT futures · ${state.chartStyle.interval} candles · ${assignment.strategy} strategy", fontSize = 11.sp, color = Muted)
            if (state.candles.isNotEmpty()) MarketSparkline(state.candles)
        }

        if (top == "Trade") {
            Section("Open a position") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Toggle("Isolated", state.marginMode == "isolated", Modifier.weight(1f)) { state.chooseMargin("isolated") }
                    Toggle("Cross", state.marginMode == "crossed", Modifier.weight(1f)) { state.chooseMargin("crossed") }
                }
                val range = state.range
                if (range != null && range.max > range.min) {
                    Text("Leverage ${state.leverage}x (${range.min}x to ${range.max}x)", fontSize = 13.sp, color = Color.White)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 5, 10, 25, 50, 100).filter { it in range.min..range.max }.forEach { x ->
                            Toggle("${x}x", state.leverage == x) { state.chooseLeverage(x); state.commitLeverage() }
                        }
                    }
                    Slider(
                        value = state.leverage.coerceIn(range.min, range.max).toFloat(),
                        onValueChange = { state.chooseLeverage(it.roundToInt()) },
                        onValueChangeFinished = { state.commitLeverage() },
                        valueRange = range.min.toFloat()..range.max.toFloat()
                    )
                } else Text("Leverage ${state.leverage}x · Bitget range unavailable", fontSize = 13.sp, color = Muted)

                Toggle(if (state.orderEntry) "Order entry unlocked · tap to lock" else "Unlock order entry", state.orderEntry, Modifier.fillMaxWidth()) {
                    state.orderEntry = !state.orderEntry
                }
                if (state.orderEntry) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Toggle("Market", !state.limit, Modifier.weight(1f)) { state.limit = false }
                        Toggle("Limit", state.limit, Modifier.weight(1f)) { state.limit = true }
                    }
                    if (state.limit) Field("Limit price", state.limitPrice) { state.limitPrice = it }
                    Field("Quantity (base asset)", state.quantity) { state.quantity = it }
                    Field("Take profit (optional)", state.takeProfit) { state.takeProfit = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action(if (state.mode == DeskMode.LIVE) "Open long" else "Buy", Positive, !state.busy, Modifier.weight(1f)) { state.review(true) }
                        Action(if (state.mode == DeskMode.LIVE) "Open short" else "Sell", Negative, !state.busy, Modifier.weight(1f)) { state.review(false) }
                    }
                    Text(
                        if (state.mode == DeskMode.LIVE) "No stop loss is used. A trailing take profit arms only in profit; a losing position stays open until you close it or it is liquidated."
                        else "Paper sell closes paper holdings; it cannot open a short.",
                        fontSize = 11.sp, color = Muted
                    )
                }
            }
        } else {
            PhoneDirectSection(state)
        }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Bots", "Logs").forEach { name -> Toggle(name, panel == name) { panel = name } }
            // Positions, pending orders and history are served by the Trade tabs, so open the real ones.
            if (onOpenTab != null) listOf("Positions", "Orders").forEach { name ->
                Toggle(name, false) { onOpenTab(name) }
            }
        }
        if (panel == "Bots") Section("Auto-trade agents") {
            Text("Day trader · long · 15m · ${assignment.dayTraderAgentId}", fontSize = 12.sp, color = Positive)
            Text("Scalper · short · 1m · ${assignment.scalperAgentId}", fontSize = 12.sp, color = Negative)
            if (state.phoneEnabled) Text("Live agents on this phone: " + if (state.phoneAgents) "ON" else "OFF", fontSize = 12.sp, color = Accent)
            Text(state.agents?.text ?: state.agentError ?: "Loading agent status…", fontSize = 12.sp, color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Run agents now", Accent, !state.busy, Modifier.weight(1f)) { state.agentsAction("run") }
                Action("Stop agents", Negative, !state.busy, Modifier.weight(1f)) { state.agentsAction("stop") }
            }
        } else Section("Activity log") {
            Field("Filter activity", filter, keyboard = KeyboardType.Text) { filter = it }
            val lines = state.log.filter { it.contains(filter, ignoreCase = true) }.take(50)
            if (lines.isEmpty()) Text("No matching activity. Order results and agent updates appear here.", fontSize = 12.sp, color = Muted)
            lines.forEach { Text(it, fontSize = 11.sp, color = Color.White) }
        }

        if (state.message.isNotBlank()) Text(state.message, fontSize = 13.sp, color = Accent)
    }
    state.Dialogs()
}

@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
            content()
        }
    }
}

@Composable
private fun Toggle(label: String, selected: Boolean, modifier: Modifier = Modifier, color: Color = Accent, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (selected) color else Raised, contentColor = if (selected) Ink else Color.White)
    ) { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
}

@Composable
internal fun Action(label: String, color: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Ink)
    ) { Text(label, fontWeight = FontWeight.Bold) }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), keyboard: KeyboardType = KeyboardType.Decimal, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true, modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard), visualTransformation = VisualTransformation.None
    )
}
