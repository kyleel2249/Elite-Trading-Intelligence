package com.scalper.bot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.accounting.LiveAccounting
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.Ticker
import com.scalper.bot.ui.theme.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(onConnectClick: () -> Unit = {}) {
    var hideBalance by remember { mutableStateOf(false) }
    var bitget by remember { mutableStateOf<Map<String, Ticker>>(emptyMap()) }
    var updatedAt by remember { mutableStateOf<Long?>(null) }
    var feedFailing by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(LiveAccounting.snapshot()) }

    // Live market data comes from public feeds (backend first, direct exchange fallback).
    LaunchedEffect(Unit) {
        while (true) {
            val latest = MarketRepository.tickers("Bitget")
            if (latest.isNotEmpty()) bitget = latest.associateBy { it.symbol }
            feedFailing = latest.isEmpty()
            live = LiveAccounting.snapshot()
            if (!feedFailing) updatedAt = System.currentTimeMillis()
            delay(4000)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgBlack)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Bitget perpetuals", color = TextSecondary, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Surface(color = CardDark, shape = RoundedCornerShape(16.dp)) {
                    Text(
                        if (feedFailing) "OFFLINE • retrying" else updatedAt?.let { "LIVE • " + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(it)) } ?: "CONNECTING",
                        color = if (feedFailing) BearRed else BullCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Live equity", color = TextSecondary, fontSize = 13.sp)
                        IconButton(onClick = { hideBalance = !hideBalance }, modifier = Modifier.size(24.dp)) {
                            Icon(
                                if (hideBalance) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle Balance",
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = if (hideBalance) "****" else live.equity?.equityUsd?.let { String.format(Locale.US, "%,.2f", it) } ?: "—",
                            color = TextPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("USDT", color = TextPrimary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
                    }
                }
                Button(
                    onClick = onConnectClick,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = BgBlack),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Text("Connect API", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }

        item { LiveAccountCard() }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LiveTickerCard("GBP/USD", bitget["GBPUSDUSDT"], Modifier.weight(1f))
                }
            }
        }

        item {
            Text("Active Scalping Pairs", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                com.scalper.bot.trading.TradingUniverse.symbols.forEach { LiveWatchRow(it, "Bitget Perp", bitget[it]) }
                if (feedFailing) Text("No market feed reachable. Check your connection; the app keeps retrying.", color = BearRed, fontSize = 11.sp)
            }
        }

        item {
            TradingDeskSection()
        }
    }
}

private fun fmtPrice(p: Double): String = when {
    p >= 1000.0 -> String.format(Locale.US, "%,.2f", p)
    p >= 1.0 -> String.format(Locale.US, "%.4f", p)
    else -> String.format(Locale.US, "%.6f", p)
}

private fun fmtChange(c: Double?): String = c?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "—"

@Composable
private fun LiveTickerCard(label: String, t: Ticker?, modifier: Modifier) =
    TickerCard(label, "Perp", t?.let { fmtPrice(it.last) } ?: "—", fmtChange(t?.change24hPct), (t?.change24hPct ?: 0.0) >= 0.0, modifier)

@Composable
private fun LiveWatchRow(pair: String, badge: String, t: Ticker?) =
    WatchlistRow(
        pair, badge, t?.let { fmtPrice(it.last) } ?: "—", t?.let { "$" + fmtPrice(it.last) } ?: "—", fmtChange(t?.change24hPct),
        (t?.change24hPct ?: 0.0) >= 0.0,
        t?.fundingRate?.let { String.format(Locale.US, "Funding %+.4f%%", it * 100.0) } ?: "Funding —"
    )

@Composable
private fun TickerCard(symbol: String, tag: String, price: String, change: String, isPositive: Boolean, modifier: Modifier) {
    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = modifier) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(symbol, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.width(6.dp))
                Text(tag, color = TextSecondary, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(price, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                Text(
                    change,
                    color = if (isPositive) BullCyan else BearRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun WatchlistRow(pair: String, badge: String, price: String, subPrice: String, change: String, isPositive: Boolean, subLabel: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pair, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                Surface(color = SurfacePill, shape = RoundedCornerShape(4.dp)) {
                    Text(badge, color = TextSecondary, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                }
            }
            Text(subLabel, color = TextSecondary, fontSize = 12.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.End) {
                Text(price, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(subPrice, color = TextSecondary, fontSize = 11.sp)
            }
            Spacer(Modifier.width(12.dp))
            Surface(
                color = if (isPositive) BullCyan else BearRed,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.width(72.dp).height(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(change, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}
