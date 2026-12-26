package com.scalper.bot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.AppGraph
import com.scalper.bot.trading.BalanceRead
import com.scalper.bot.trading.DirectExchange
import com.scalper.bot.trading.EntryStopPolicy
import com.scalper.bot.trading.ExchangePosition
import com.scalper.bot.trading.FuturesBalance
import com.scalper.bot.trading.IdleWallet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import com.scalper.bot.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetsScreen(
    onOpenTradeTab: () -> Unit = {},
    updateLabel: String = "Update",
    onUpdate: () -> Unit = {},
    onVaultClosed: () -> Unit = {}
) {
    val subTabs = listOf("Overview", "Spot", "Futures", "Earn")
    var selectedSubTab by remember { mutableStateOf("Overview") }
    var showUpgradeBanner by remember { mutableStateOf(true) }
    var hideBalances by remember { mutableStateOf(false) }
    var expandBreakdown by remember { mutableStateOf(false) }
    var activeSection by remember { mutableStateOf("Assets") }
    var showApiSheet by remember { mutableStateOf(false) }
    val vaultDrafts = remember { VaultDrafts() }

    // Read from Bitget with the keys saved on this phone. Nothing is shown that Bitget did not report.
    var balance by remember { mutableStateOf<FuturesBalance?>(null) }
    var positions by remember { mutableStateOf<List<ExchangePosition>>(emptyList()) }
    var accountNote by remember { mutableStateOf("Checking the Bitget account…") }
    var idle by remember { mutableStateOf<IdleWallet?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var activeModalAction by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refreshTick, showApiSheet) {
        if (showApiSheet) return@LaunchedEffect
        val credentials = withContext(Dispatchers.IO) { AppGraph.secureStore?.credentials("Bitget") }
        if (credentials == null) {
            balance = null; idle = null; positions = emptyList(); accountNote = "Save your Bitget API key in the vault to see your balance."
            return@LaunchedEffect
        }
        accountNote = "Reading Bitget…"
        val exchange = DirectExchange()
        when (val read = exchange.readBalance(credentials)) {
            is BalanceRead.Failed -> {
                balance = null; idle = null; positions = emptyList(); accountNote = read.message
            }
            is BalanceRead.Ok -> {
                balance = read.balance
                accountNote = if (read.balance.unified) "Bitget Unified Trading Account, read from this phone." else "Bitget USDT futures, read from this phone."
                idle = exchange.idleUsdt(credentials)
                positions = exchange.positions("bitget", credentials).orEmpty()
            }
        }
    }

    fun money(value: Double?): String = when {
        hideBalances -> "****"
        value == null -> "—"
        else -> String.format(Locale.US, "%,.2f", value)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgBlack)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(subTabs) { tab ->
                        val active = selectedSubTab == tab
                        Text(
                            text = tab,
                            color = if (active) TextPrimary else TextSecondary,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 15.sp,
                            modifier = Modifier.clickable { selectedSubTab = tab }
                        )
                    }
                }

                IconButton(onClick = { showApiSheet = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Key, contentDescription = "API Vault", tint = BullCyan, modifier = Modifier.size(18.dp))
                }
            }
        }

        

        if (showUpgradeBanner) {
            item {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Outlined.Info,
                                contentDescription = null,
                                tint = TextPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Balances and positions come straight from your Bitget account.",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = TextSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { showUpgradeBanner = false }
                        )
                    }
                }
            }
        }

        if (true) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Total balance", color = TextSecondary, fontSize = 13.sp)
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = if (hideBalances) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle Balance Visibility",
                                tint = TextSecondary,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { hideBalances = !hideBalances }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(
                                Icons.Default.Analytics,
                                contentDescription = "PnL Analytics",
                                tint = TextPrimary,
                                modifier = Modifier.size(18.dp).clickable { expandBreakdown = !expandBreakdown }
                            )
                            Icon(
                                Icons.Default.History,
                                contentDescription = "Execution History",
                                tint = TextPrimary,
                                modifier = Modifier.size(18.dp).clickable { showApiSheet = true }
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = money(balance?.equityUsdt),
                            color = TextPrimary,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "USDT ▾",
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(bottom = 5.dp)
                        )
                    }

                    Text(
                        text = accountNote,
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    idle?.takeIf { it.availableUsdt > 0.0 }?.let { wallet ->
                        Text(
                            text = "${money(wallet.availableUsdt)} USDT is in your ${wallet.name} wallet. Transfer it in Bitget to trade with it.",
                            color = BullCyan,
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = "Refresh balance",
                        color = BullCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { refreshTick++ }.padding(vertical = 4.dp)
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandBreakdown = !expandBreakdown }
                            .padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (expandBreakdown) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            contentDescription = "Expand Breakdown",
                            tint = TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    if (expandBreakdown) {
                        Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                VenueRow("Equity", "${money(balance?.equityUsdt)} USDT", balance != null)
                                VenueRow("Available", "${money(balance?.availableUsdt)} USDT", balance != null)
                                idle?.let { VenueRow("${it.name} wallet", "${money(it.availableUsdt)} USDT", true) }
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { activeModalAction = "Add funds" },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgBlack),
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Add funds", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }

                    Button(
                        onClick = { activeModalAction = "Withdraw" },
                        colors = ButtonDefaults.buttonColors(containerColor = SurfacePill, contentColor = TextPrimary),
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Withdraw", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }

                    Button(
                        onClick = { activeModalAction = "Transfer" },
                        colors = ButtonDefaults.buttonColors(containerColor = SurfacePill, contentColor = TextPrimary),
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Transfer", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        listOf("Assets", "Accounts").forEach { tab ->
                            val active = activeSection == tab
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { activeSection = tab }
                            ) {
                                Text(
                                    text = tab,
                                    color = if (active) TextPrimary else TextSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 16.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                Box(
                                    Modifier
                                        .width(20.dp)
                                        .height(3.dp)
                                        .background(if (active) TextPrimary else Color.Transparent, RoundedCornerShape(2.dp))
                                )
                            }
                        }
                    }

                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = "Account Info",
                        tint = TextSecondary,
                        modifier = Modifier.size(16.dp).clickable { showApiSheet = true }
                    )
                }
            }

            if (activeSection == "Assets") {
                if (positions.isEmpty()) {
                    item { Text(if (balance == null) accountNote else "No open Bitget futures positions.", color = TextSecondary, fontSize = 12.sp) }
                }
                items(positions) { position ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onOpenTradeTab() }.padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(position.symbol, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("${position.side} • ${if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) { if (position.stopLoss != null) "take-profit and stop" else "take-profit only" } else if (position.isProtected) "stop-loss on exchange" else "NO STOP-LOSS"}", color = if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY || position.isProtected) TextSecondary else BearRed, fontSize = 12.sp)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            position.liquidationPrice?.let { Text("Liq ${String.format(Locale.US, "%.5f", it)}", color = TextSecondary, fontSize = 11.sp) }
                            Text(if (hideBalances) "****" else String.format(Locale.US, "%.4f", position.size), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("${money(position.notionalUsd)} USDT", color = TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            } else {
                item {
                    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VenueRow("Bitget Futures equity", "${money(balance?.equityUsdt)} USDT", balance != null)
                            VenueRow("Available margin", "${money(balance?.availableUsdt)} USDT", balance != null)
                            idle?.let { VenueRow("${it.name} wallet", "${money(it.availableUsdt)} USDT", true) }
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Your asset safety, our responsibility",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        item {
            Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Encrypted Local Key Vault & Capital Guard protects your bot keys and risk limits.",
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Configure API Keys",
                            color = BullCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { showApiSheet = true }
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.Default.Security, contentDescription = null, tint = SurfacePill, modifier = Modifier.size(42.dp))
                }
            }
        }

        item {
            Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Proof of Reserves & Venue Sync",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Verify exchange API permissions (Trade + Read, no withdrawal required).",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable { showApiSheet = true }
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.Default.AccountBalance, contentDescription = null, tint = SurfacePill, modifier = Modifier.size(38.dp))
                }
            }
        }

        item {
            Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = BullCyan)
                        Spacer(Modifier.width(8.dp))
                        Text("App updates", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        "Check GitHub for the latest signed Sigmael Auto Trade release, verify its SHA-256 digest, then open Android's installer.",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Button(
                        onClick = onUpdate,
                        colors = ButtonDefaults.buttonColors(containerColor = BullCyan, contentColor = BgBlack),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (updateLabel == "Update") "Update App" else updateLabel, fontWeight = FontWeight.Bold) }
                }
            }
        }

        item { ClosedPositionsCard() }
        item { Spacer(Modifier.height(16.dp)) }
    }

    if (activeModalAction != null) {
        AlertDialog(
            onDismissRequest = { activeModalAction = null },
            containerColor = CardDark,
            title = { Text(activeModalAction!!, color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text("This app never moves funds, and its API key should not allow withdrawals. Do this in the official Bitget app or website, then refresh.", color = TextSecondary, fontSize = 12.sp)
            },
            confirmButton = {
                Button(
                    onClick = { activeModalAction = null; refreshTick++ },
                    colors = ButtonDefaults.buttonColors(containerColor = BullCyan, contentColor = BgBlack)
                ) { Text("Refresh balance", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { activeModalAction = null }) { Text("Close", color = TextSecondary) } }
        )
    }

    if (showApiSheet) {
        ApiVaultDialog(drafts = vaultDrafts, onClose = { showApiSheet = false; onVaultClosed() })
    }
}

@Composable
private fun VenueRow(title: String, value: String, connected: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(if (connected) BullCyan else BearRed, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(title, color = TextSecondary, fontSize = 13.sp)
        }
        Text(value, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}
