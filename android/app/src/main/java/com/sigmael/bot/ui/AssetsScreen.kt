package com.sigmael.bot.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sigmael.bot.BuildConfig
import com.sigmael.bot.domain.AccountOverview
import com.sigmael.bot.domain.AccountParsers
import com.sigmael.bot.domain.ClosedPosition
import com.sigmael.bot.domain.CoinHolding
import com.sigmael.bot.domain.DirectPosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val Panel = Color(0xFF12161C)
private val Raised = Color(0xFF1A2029)
private val Muted = Color(0xFF8B94A3)
private val Accent = Color(0xFF22D3EE)
private val Positive = Color(0xFF0ECB81)
private val Negative = Color(0xFFF6465D)

private val SubTabs = listOf("Overview", "Spot", "Futures", "Earn")

/**
 * The account at Bitget as this phone's keys see it: balances, holdings, open and closed positions.
 * Nothing is shown that Bitget did not report, and this page cannot move funds.
 */
@Composable
fun AssetsScreen(
    state: TradeDeskState,
    updateLabel: String,
    onUpdate: () -> Unit,
    onOpenTrade: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val phone = state.phone
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("assets_page", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()

    var subTab by rememberSaveable { mutableStateOf("Overview") }
    var section by rememberSaveable { mutableStateOf("Assets") }
    var hidden by remember { mutableStateOf(prefs.getBoolean("hidden", false)) }
    var banner by remember { mutableStateOf(!prefs.getBoolean("bannerDismissed", false)) }
    var breakdown by rememberSaveable { mutableStateOf(false) }
    var showClosed by rememberSaveable { mutableStateOf(false) }
    var showKeys by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var data by remember { mutableStateOf<AccountOverview?>(null) }
    var loading by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("Checking the Bitget account…") }

    LaunchedEffect(tick) {
        if (!phone.hasKeys) {
            data = null
            note = "Save your Bitget API key in the vault to see your balance."
            return@LaunchedEffect
        }
        loading = true
        note = "Reading Bitget…"
        try {
            val read = phone.overview()
            data = read
            note = read.futures.problem ?: ("Bitget account, read from this phone at " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + ".")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            data = null
            note = e.message ?: "Bitget could not be read."
        } finally {
            loading = false
        }
    }

    fun money(value: Double?, decimals: Int = 2): String = when {
        hidden -> "****"
        value == null -> "—"
        else -> String.format(Locale.US, "%,.${decimals}f", value)
    }

    val futures = data?.futures?.value
    val positions = data?.positions?.value.orEmpty()
    val spot = data?.spot?.value.orEmpty()
    val funding = data?.funding?.value.orEmpty()
    val earn = data?.earn?.value.orEmpty()
    val closed = data?.closed?.value.orEmpty()
    val idleUsdt = funding.firstOrNull { it.coin == "USDT" }?.let { it.available ?: it.total } ?: 0.0

    LazyColumn(modifier.padding(horizontal = 16.dp), state = list, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(key = "tabs") {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubTabs.forEach { tab ->
                        Text(
                            tab,
                            color = if (subTab == tab) Color.White else Muted,
                            fontWeight = if (subTab == tab) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 15.sp,
                            modifier = Modifier.clickable(role = Role.Tab) { subTab = tab }.padding(horizontal = 6.dp, vertical = 12.dp)
                        )
                    }
                }
                Link("API Vault") { showKeys = true }
            }
        }

        if (banner) item(key = "banner") {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Balances and positions come straight from your Bitget account.", color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Link("Dismiss") { banner = false; prefs.edit().putBoolean("bannerDismissed", true).apply() }
                }
            }
        }

        item(key = "total") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Total balance", color = Muted, fontSize = 13.sp)
                    Link(if (hidden) "Show" else "Hide") { hidden = !hidden; prefs.edit().putBoolean("hidden", hidden).apply() }
                    Spacer(Modifier.weight(1f))
                    Link("Breakdown") { breakdown = !breakdown }
                    Link("History") {
                        subTab = "Overview"
                        showClosed = true
                        scope.launch { list.animateScrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
                    }
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(money(futures?.equityUsdt), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Text("USDT", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(bottom = 5.dp))
                }
                Text(note, color = Muted, fontSize = 12.sp)
                if (idleUsdt > 0.0) Text("${money(idleUsdt)} USDT is in your Funding wallet. Transfer it in Bitget to trade with it.", color = Accent, fontSize = 12.sp)
                Link(if (loading) "Refreshing…" else "Refresh balance") { if (!loading) tick++ }
                if (breakdown) Card {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        VenueRow("Equity", "${money(futures?.equityUsdt)} USDT", futures != null)
                        VenueRow("Available", "${money(futures?.availableUsdt)} USDT", futures != null)
                        VenueRow("Unrealised PnL", "${money(futures?.unrealisedPnl)} USDT", futures != null)
                        VenueRow("Funding wallet", "${money(if (data?.funding?.value != null) idleUsdt else null)} USDT", data?.funding?.value != null)
                    }
                }
            }
        }

        item(key = "actions") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Add funds", Color.White, Color.Black, Modifier.weight(1f)) { action = "Add funds" }
                Pill("Withdraw", Raised, Color.White, Modifier.weight(1f)) { action = "Withdraw" }
                Pill("Transfer", Raised, Color.White, Modifier.weight(1f)) { action = "Transfer" }
            }
        }

        when (subTab) {
            "Overview" -> {
                item(key = "sections") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        listOf("Assets", "Accounts").forEach { name ->
                            Column(Modifier.clickable(role = Role.Tab) { section = name }.padding(end = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(name, color = if (section == name) Color.White else Muted, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Spacer(Modifier.height(4.dp))
                                Box(Modifier.width(20.dp).height(3.dp).background(if (section == name) Color.White else Color.Transparent, RoundedCornerShape(2.dp)))
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Link("Account info") { showInfo = true }
                    }
                }
                if (section == "Assets") {
                    if (positions.isEmpty()) item(key = "no-positions") { Empty(data?.positions?.problem ?: if (data == null) note else "No open Bitget futures positions.") }
                    items(positions) { PositionRow(it, hidden, ::money, onOpenTrade) }
                } else item(key = "accounts") {
                    Card {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VenueRow("Bitget trading equity", "${money(futures?.equityUsdt)} USDT", futures != null)
                            VenueRow("Available margin", "${money(futures?.availableUsdt)} USDT", futures != null)
                            VenueRow("Funding wallet", "${funding.size} coins", data?.funding?.value != null)
                            VenueRow("Earn", "${earn.size} coins", data?.earn?.value != null)
                        }
                    }
                }
            }
            "Spot" -> {
                item(key = "spot-title") { Heading("Trading account coins") }
                if (spot.isEmpty()) item(key = "no-spot") { Empty(data?.spot?.problem ?: if (data == null) note else "Bitget reports no coins here.") }
                items(spot) { HoldingRow(it, ::money) }
                item(key = "funding-title") { Heading("Funding wallet") }
                if (funding.isEmpty()) item(key = "no-funding") { Empty(data?.funding?.problem ?: if (data == null) note else "The Funding wallet is empty.") }
                items(funding) { HoldingRow(it, ::money) }
            }
            "Futures" -> {
                item(key = "futures-summary") {
                    Card {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            VenueRow("Equity", "${money(futures?.equityUsdt)} USDT", futures != null)
                            VenueRow("Available margin", "${money(futures?.availableUsdt)} USDT", futures != null)
                            VenueRow("Unrealised PnL", "${money(futures?.unrealisedPnl)} USDT", futures != null)
                            VenueRow("Open positions", positions.size.toString(), data?.positions?.value != null)
                        }
                    }
                }
                if (positions.isEmpty()) item(key = "no-futures") { Empty(data?.positions?.problem ?: if (data == null) note else "No open Bitget futures positions.") }
                items(positions) { PositionRow(it, hidden, ::money, onOpenTrade) }
            }
            else -> {
                item(key = "earn-title") { Heading("Earn holdings") }
                if (earn.isEmpty()) item(key = "no-earn") {
                    Empty(data?.earn?.problem?.let { "$it\nGive the API key Earn read permission to list these." } ?: if (data == null) note else "No assets in Bitget Earn.")
                }
                items(earn) { HoldingRow(it, ::money) }
            }
        }

        item(key = "safety-title") { Text("Your asset safety", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp) }
        item(key = "vault") {
            Card {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Your Bitget keys are encrypted on this phone, with order-size and daily-order limits.", color = Color.White, fontSize = 13.sp)
                    Link("Configure API keys") { showKeys = true }
                }
            }
        }
        item(key = "permissions") {
            Card {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Key permissions", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("Allow read and futures trading. Leave withdrawal and transfer OFF.", color = Muted, fontSize = 12.sp)
                }
            }
        }
        item(key = "updates") {
            Card {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("App updates", color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text("Installed: ${BuildConfig.VERSION_NAME}. Download the latest signed release and install it from inside the app.", color = Muted, fontSize = 12.sp)
                    Pill(if (updateLabel == "Update") "Update App" else updateLabel, Accent, Color.Black, Modifier.fillMaxWidth(), onUpdate)
                }
            }
        }
        item(key = "closed") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "CLOSED POSITIONS • NET AFTER COSTS  " + if (showClosed) "▲" else "▼",
                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { showClosed = !showClosed }.padding(vertical = 14.dp)
                )
                if (showClosed) ClosedList(closed, data?.closed?.problem ?: if (data == null) note else null, ::money)
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    action?.let { name ->
        AlertDialog(
            onDismissRequest = { action = null },
            title = { Text(name) },
            text = { Text("This app never moves funds, and its API key should not allow withdrawals. Do this in the official Bitget app or website, then refresh.") },
            confirmButton = { TextButton(onClick = { action = null; tick++ }) { Text("Refresh balance") } },
            dismissButton = { TextButton(onClick = { action = null }) { Text("Close") } }
        )
    }
    if (showInfo) AlertDialog(
        onDismissRequest = { showInfo = false },
        title = { Text("Account info") },
        text = { Text("Total balance is Bitget's account equity in USDT, including open profit and loss. Funding wallet and Earn holdings are listed separately and cannot margin a futures trade until you move them in Bitget.") },
        confirmButton = { TextButton(onClick = { showInfo = false }) { Text("Close") } }
    )
    if (showKeys) BitgetKeysDialog(
        state,
        onClose = { showKeys = false },
        onRemoved = { showKeys = false; tick++ },
        onSaved = { showKeys = false; tick++ }
    )
}

@Composable
private fun ClosedList(closed: List<ClosedPosition>, problem: String?, money: (Double?, Int) -> String) {
    if (closed.isEmpty()) {
        Empty(problem ?: "No positions closed in the last 30 days.")
        return
    }
    val wins = closed.count { it.netProfit > 0 }
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val net = closed.sumOf { it.netProfit }
            Text("Last 30 days: ${closed.size} closed • ${wins * 100 / closed.size}% won • net ${money(net, 2)} USDT", color = if (net >= 0) Positive else Negative, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Net profit by pair", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            AccountParsers.byPair(closed).forEach {
                Text("${it.symbol} • ${it.trades} trades • ${it.wins} won • fees ${money(it.fees, 4)} • funding ${money(it.funding, 4)} • net ${money(it.net, 4)}", color = Color.White, fontSize = 11.sp)
            }
        }
    }
    val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    closed.take(30).forEach {
        Card {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("${it.symbol} ${if (it.long) "LONG" else "SHORT"} • ${if (it.closedAtMillis > 0) stamp.format(Date(it.closedAtMillis)) else "—"}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Size ${money(it.size, 4)} • ${money(it.openPrice, 5)} → ${money(it.closePrice, 5)}", color = Muted, fontSize = 11.sp)
                Text("Realised ${money(it.realised, 4)} • fees ${money(it.fees, 4)} • funding ${money(it.funding, 4)}", color = Muted, fontSize = 11.sp)
                Text("Net ${money(it.netProfit, 4)} USDT", color = if (it.netProfit >= 0) Positive else Negative, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PositionRow(p: DirectPosition, hidden: Boolean, money: (Double?, Int) -> String, onOpen: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(p.symbol) }.padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Column {
            Text(p.symbol, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("${if (p.long) "LONG" else "SHORT"} • ${p.marginMode}", color = Muted, fontSize = 12.sp)
            Text("PnL ${money(p.pnl, 2)} USDT", color = if (p.pnl >= 0) Positive else Negative, fontSize = 12.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            p.liquidationPrice?.let { Text("Liq ${String.format(Locale.US, "%.5f", it)}", color = Muted, fontSize = 11.sp) }
            Text(if (hidden) "****" else String.format(Locale.US, "%.4f", p.size), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("${money(p.size * (if (p.mark > 0) p.mark else p.entry), 2)} USDT", color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun HoldingRow(h: CoinHolding, money: (Double?, Int) -> String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Column {
            Text(h.coin, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            h.available?.let { Text("Available ${money(it, 6)}", color = Muted, fontSize = 11.sp) }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(money(h.total, 6), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            h.usdValue?.let { Text("≈ ${money(it, 2)} USD", color = Muted, fontSize = 11.sp) }
        }
    }
}

@Composable
private fun VenueRow(title: String, value: String, connected: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(if (connected) Positive else Negative, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(title, color = Muted, fontSize = 13.sp)
        }
        Text(value, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.padding(14.dp)) { content() }
    }
}

@Composable
private fun Link(text: String, onClick: () -> Unit) {
    Text(text, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 10.dp))
}

@Composable
private fun Heading(text: String) {
    Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
}

@Composable
private fun Empty(text: String) {
    Text(text, color = Muted, fontSize = 12.sp)
}

@Composable
private fun Pill(text: String, container: Color, content: Color, modifier: Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(22.dp), colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content)) {
        Text(text, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
    }
}
