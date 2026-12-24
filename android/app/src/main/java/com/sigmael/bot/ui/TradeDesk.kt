package com.sigmael.bot.ui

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
import com.sigmael.bot.data.TradeApiClient
import com.sigmael.bot.data.UnreachableException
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

    val pairs = mutableStateListOf<String>().apply {
        val saved = prefs.getString("pairs", null)?.split(",")?.mapNotNull(TradeRules::normalizePair).orEmpty()
        addAll(saved.ifEmpty { listOf("BTCUSDT", "ETHUSDT", "SOLUSDT") })
    }
    /** Forex contracts Bitget lists that are not selected by default. */
    val moreForex = mutableStateListOf<String>()
    var pairNote by mutableStateOf("")
        private set
    var active by mutableStateOf(prefs.getString("active", null)?.takeIf { it in pairs } ?: pairs.first())
        private set
    var styles by mutableStateOf(
        DeskStyle.entries.filter { it.wire in (prefs.getStringSet("styles", null) ?: setOf(DeskStyle.DAY_TRADING.wire)) }.toSet()
    )
        private set
    var chartStyle by mutableStateOf(styles.firstOrNull() ?: DeskStyle.DAY_TRADING)
        private set
    var setupFamilies by mutableStateOf(prefs.getStringSet("setupFamilies", null)?.toSet() ?: setOf("liquidity_sweep_fvg", "breakout_retest"))
        private set
    var strategies by mutableStateOf(prefs.getStringSet("strategies", null)?.toSet() ?: setOf("scalp", "intraday"))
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
    var stopLoss by mutableStateOf("")
    var takeProfit by mutableStateOf("")
    var newPair by mutableStateOf("")
    var message by mutableStateOf("")
        private set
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

    init {
        api.leverage = leverage
        api.marginMode = marginMode
        seed(TradeRules.FOREX_PERPETUALS)
    }

    /** Adds each built-in forex pair once, so one the user removes stays removed. */
    private fun seed(symbols: List<String>) {
        val seeded = prefs.getStringSet("seeded", null).orEmpty()
        val fresh = symbols.filterNot { it in seeded }
        if (fresh.isEmpty()) return
        fresh.filterNot { it in pairs }.take(30 - pairs.size).forEach { pairs.add(it) }
        prefs.edit().putStringSet("seeded", seeded + fresh).putString("pairs", pairs.joinToString(",")).apply()
    }

    suspend fun refreshForex() {
        try {
            val found = api.forexPairs().filterNot { it in TradeRules.FOREX_PERPETUALS }
            moreForex.clear()
            moreForex.addAll(found)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The built-in forex pairs stay available when Bitget's list cannot be read.
        }
    }

    private fun save() {
        prefs.edit().putString("pairs", pairs.joinToString(",")).putString("active", active)
            .putStringSet("styles", styles.map { it.wire }.toSet())
            .putStringSet("setupFamilies", setupFamilies)
            .putStringSet("strategies", strategies)
            .putInt("leverage", leverage).putString("marginMode", marginMode).apply()
    }

    /** Running agents follow the selection straight away. */
    private fun sync() {
        if (agents?.enabled != true) return
        scope.launch {
            try {
                api.sync(pairs.toList(), styles, setupFamilies, strategies)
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
        message = if (next == DeskMode.LIVE) "LIVE uses real money on Bitget USDT futures." else "DEMO fills are simulated. No exchange is contacted."
    }

    private fun clearMarket() {
        price = null
        candles = emptyList()
    }

    fun select(symbol: String) {
        if (symbol == active) return
        active = symbol
        // Prices typed for one pair are meaningless for another.
        limitPrice = ""; stopLoss = ""; takeProfit = ""; quantity = ""
        clearMarket()
        save()
    }

    fun toggleSetup(family: String) {
        setupFamilies = if (family in setupFamilies) setupFamilies - family else setupFamilies + family
        save()
        sync()
    }

    fun toggleStrategy(strategy: String) {
        strategies = if (strategy in strategies) strategies - strategy else strategies + strategy
        save()
        sync()
    }

    fun toggleStyle(style: DeskStyle) {
        styles = if (style in styles) styles - style else styles + style
        chartStyle = if (style in styles) style else styles.firstOrNull() ?: style
        candles = emptyList()
        save()
        sync()
    }

    fun addPair() {
        val symbol = TradeRules.normalizePair(newPair)
        if (symbol == null) { pairNote = "Enter a pair such as XRPUSDT, EUR/USD, XAUUSD or CL."; return }
        if (symbol in pairs) { newPair = ""; pairNote = "$symbol is selected."; select(symbol); return }
        if (pairs.size >= 30) { pairNote = "30 pairs is the maximum. Remove one first."; return }
        pairNote = "Checking $symbol…"
        scope.launch {
            val note = try {
                api.price(symbol)
                "Added $symbol."
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnreachableException) {
                "Added $symbol. It could not be checked: network unavailable."
            } catch (e: Exception) {
                pairNote = e.message ?: "Could not add $symbol."
                return@launch
            }
            if (symbol !in pairs && pairs.size < 30) pairs.add(0, symbol) // first, so it is on screen
            newPair = ""
            select(symbol)
            save()
            sync()
            pairNote = note
        }
    }

    /** Selects a listed future, adding it to the watchlist first. */
    fun pick(symbol: String) {
        val added = symbol !in pairs
        if (added) {
            if (pairs.size >= 30) { pairNote = "30 pairs is the maximum. Remove one first."; return }
            pairs.add(0, symbol)
        }
        select(symbol)
        save()
        if (added) sync()
    }

    fun removeActive() {
        if (pairs.size < 2) { pairNote = "Keep at least one pair."; return }
        val gone = active
        select(pairs.first { it != gone })
        pairs.remove(gone)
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
            TradeRules.positive(stopLoss), TradeRules.positive(takeProfit)
        )
        val problem = TradeRules.problem(ticket, price)
        if (problem != null) message = problem else pending = Pending.Order(ticket)
    }

    fun agentsAction(action: String) {
        if (busy) return
        when {
            action != "stop" && styles.isEmpty() -> message = "Choose scalping, day trading or both."
            action != "stop" && setupFamilies.isEmpty() -> message = "Choose at least one setup family."
            action != "stop" && strategies.isEmpty() -> message = "Choose at least one signal strategy."
            action != "stop" && mode == DeskMode.LIVE -> pending = Pending.LiveAgents(action)
            else -> sendAgents(action, mode)
        }
    }

    private fun sendAgents(action: String, sendMode: DeskMode) = perform {
        val result = api.autoTrade(action, sendMode, pairs.toList(), styles, setupFamilies, strategies)
        refreshAgents()
        result
    }

    suspend fun refreshAgents() {
        try {
            val next = api.agentStatus()
            agents = next
            agentError = null
            AgentService.set(app, next.enabled)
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
                title = { Text(if (current.ticket.mode == DeskMode.LIVE) "Send REAL order?" else "Place demo order?") },
                text = { Text(current.ticket.summary() + if (current.ticket.mode == DeskMode.LIVE) "\n${leverage}x $marginMode" else "") },
                confirmButton = {
                    TextButton(onClick = { pending = null; perform { api.placeOrder(current.ticket) } }) {
                        Text(if (current.ticket.mode == DeskMode.LIVE) "Send to Bitget" else "Place")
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
                            Text("Pairs: " + pairs.joinToString(", ") + "\nStyles: " + styles.joinToString(", ") { it.label } + "\nSetups: " + setupFamilies.joinToString(", ") + "\nStrategies: " + strategies.joinToString(", ") + "\nUp to ${leverage}x $marginMode\nType LIVE to confirm.")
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
fun TradeDesk(state: TradeDeskState) {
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
    LaunchedEffect(Unit) { state.refreshForex() }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                state.refreshAgents()
                delay(30_000)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("DEMO", state.mode == DeskMode.DEMO, Modifier.weight(1f)) { state.changeMode(DeskMode.DEMO) }
            Toggle("LIVE", state.mode == DeskMode.LIVE, Modifier.weight(1f), Negative) { state.changeMode(DeskMode.LIVE) }
        }

        Section("Trading pairs") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.pairs.filterNot(TradeRules::isForex).forEach { pair -> Toggle(pair, pair == state.active) { state.select(pair) } }
            }
            Field("Add pair: XRPUSDT, EUR/USD, XAUUSD, CL", state.newPair, keyboard = KeyboardType.Ascii) { state.newPair = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("Add pair", false, Modifier.weight(1f)) { state.addPair() }
                Toggle("Remove " + state.active, false, Modifier.weight(1f)) { state.removeActive() }
            }
            if (state.pairNote.isNotBlank()) Text(state.pairNote, fontSize = 12.sp, color = Accent)
            val forex = state.pairs.filter(TradeRules::isForex)
            if (forex.isNotEmpty()) {
                Text("Forex futures", fontSize = 11.sp, color = Muted)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    forex.forEach { pair -> Toggle(pair.removeSuffix("USDT"), pair == state.active) { state.select(pair) } }
                }
            }
            val more = state.moreForex.filterNot { it in state.pairs }
            if (more.isNotEmpty()) {
                Text("More forex futures on Bitget", fontSize = 11.sp, color = Muted)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    more.forEach { pair -> Toggle("+ " + pair.removeSuffix("USDT"), false) { state.pick(pair) } }
                }
            }
            Text("Commodity futures", fontSize = 11.sp, color = Muted)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TradeRules.COMMODITY_PERPETUALS.forEach { (symbol, label) ->
                    Toggle(if (symbol in state.pairs) label else "+ $label", symbol == state.active) { state.pick(symbol) }
                }
            }
            Text("Auto-trade uses only the pairs selected here.", fontSize = 11.sp, color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeskStyle.entries.forEach { style -> Toggle(style.label, style in state.styles, Modifier.weight(1f)) { state.toggleStyle(style) } }
            }
            Text("SETUP FAMILIES · agents may execute only checked setups", fontSize = 11.sp, color = Muted, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("Liquidity sweep + FVG", "liquidity_sweep_fvg" in state.setupFamilies, Modifier.weight(1f)) { state.toggleSetup("liquidity_sweep_fvg") }
                Toggle("Breakout + retest", "breakout_retest" in state.setupFamilies, Modifier.weight(1f)) { state.toggleSetup("breakout_retest") }
            }
            Text("SIGNAL STRATEGIES · every checked strategy must confirm", fontSize = 11.sp, color = Muted, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("scalp" to "Scalp", "intraday" to "Intraday", "swing" to "Swing", "position" to "Position").forEach { (key, label) ->
                    Toggle(label, key in state.strategies, Modifier.weight(1f)) { state.toggleStrategy(key) }
                }
            }
            Text("Selections are saved on this device and synchronized to the server. Unchecked setups and strategies cannot authorize agent execution.", fontSize = 11.sp, color = Muted)
            Text(state.active + " · " + (state.price?.let { it.toBigDecimal().toPlainString() } ?: "price unavailable"), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("Bitget USDT futures · " + state.chartStyle.interval + " candles", fontSize = 11.sp, color = Muted)
            if (state.candles.isNotEmpty()) MarketSparkline(state.candles)
        }

        Section("Margin and leverage") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("Isolated", state.marginMode == "isolated", Modifier.weight(1f)) { state.chooseMargin("isolated") }
                Toggle("Cross", state.marginMode == "crossed", Modifier.weight(1f)) { state.chooseMargin("crossed") }
            }
            val range = state.range
            if (range != null && range.max > range.min) {
                Text("${state.leverage}x · ${state.active}: ${range.min}x to ${range.max}x", fontSize = 13.sp, color = Color.White)
                Slider(
                    value = state.leverage.coerceIn(range.min, range.max).toFloat(),
                    onValueChange = { state.chooseLeverage(it.roundToInt()) },
                    onValueChangeFinished = { state.commitLeverage() },
                    valueRange = range.min.toFloat()..range.max.toFloat()
                )
            } else Text("${state.leverage}x · Bitget range unavailable", fontSize = 13.sp, color = Muted)
        }

        Section("Order entry") {
            Toggle(if (state.orderEntry) "Order entry ENABLED · tap to lock" else "Enable order entry", state.orderEntry, Modifier.fillMaxWidth()) {
                state.orderEntry = !state.orderEntry
            }
            if (state.orderEntry) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Toggle("Market", !state.limit, Modifier.weight(1f)) { state.limit = false }
                    Toggle("Limit", state.limit, Modifier.weight(1f)) { state.limit = true }
                }
                Field("Quantity (base asset)", state.quantity) { state.quantity = it }
                if (state.limit) Field("Limit price", state.limitPrice) { state.limitPrice = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Stop loss", state.stopLoss, Modifier.weight(1f)) { state.stopLoss = it }
                    Field("Take profit", state.takeProfit, Modifier.weight(1f)) { state.takeProfit = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(if (state.mode == DeskMode.LIVE) "Buy / Long" else "Buy", Positive, !state.busy, Modifier.weight(1f)) { state.review(true) }
                    Action(if (state.mode == DeskMode.LIVE) "Sell / Short" else "Sell", Negative, !state.busy, Modifier.weight(1f)) { state.review(false) }
                }
                Text(
                    if (state.mode == DeskMode.LIVE) "Live orders open a position and require stop loss and take profit. Close positions in Bitget."
                    else "Demo sell closes demo holdings; it cannot open a short.",
                    fontSize = 11.sp, color = Muted
                )
            }
        }

        Section("Auto-trade agents") {
            Text(state.agents?.text ?: state.agentError ?: "Loading agent status…", fontSize = 12.sp, color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Start auto-trade", Positive, !state.busy, Modifier.weight(1f)) { state.agentsAction("start") }
                Action("Stop", Negative, !state.busy, Modifier.weight(1f)) { state.agentsAction("stop") }
            }
            Action("Run agents now", Accent, !state.busy, Modifier.fillMaxWidth()) { state.agentsAction("run") }
        }

        if (state.message.isNotBlank()) Text(state.message, fontSize = 13.sp, color = Accent)
    }
    state.Dialogs()
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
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
private fun Action(label: String, color: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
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
