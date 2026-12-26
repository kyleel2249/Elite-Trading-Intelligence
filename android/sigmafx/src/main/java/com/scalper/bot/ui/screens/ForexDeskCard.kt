package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.AppGraph
import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.trading.CurrencyStrength
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.FxMarketHours
import com.scalper.bot.trading.FxPositionSizer
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import java.util.Locale

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, modifier = modifier, singleLine = true, label = { Text(label, fontSize = 10.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

/** FX market status, currency strength and a risk-based position sizer. It informs only; it never places an order. */
@Composable
fun ForexDeskCard() {
    // Selected pairs only: perpetuals from Pairs to trade plus the selected Forex CFDs. No fixed list.
    val deskPairs = (com.scalper.bot.trading.PairStore.selection.all + com.scalper.bot.trading.ForexPairStore.selection.all).distinct()
    var chosen by rememberSaveable { mutableStateOf("") }
    val pair: String? = chosen.takeIf { it in deskPairs } ?: deskPairs.firstOrNull()
    var balance by rememberSaveable { mutableStateOf("1000") }
    var risk by rememberSaveable { mutableStateOf("1") }
    var stop by rememberSaveable { mutableStateOf("20") }
    var leverage by rememberSaveable { mutableStateOf("10") }
    var price by remember { mutableStateOf<Double?>(null) }
    var strength by remember { mutableStateOf<List<Pair<String, Double>>>(emptyList()) }
    var strengthNote by remember { mutableStateOf("Loading currency strength...") }

    LaunchedEffect(pair) {
        price = null
        if (pair == null) {
            strength = emptyList()
            strengthNote = "No pair is selected, so nothing is analysed. Select a pair to use the desk."
            return@LaunchedEffect
        }
        try {
            price = if (pair.endsWith("USDT")) MarketRepository.lastPrice(pair, ExchangePolicy.LABEL)
                else MarketRepository.forexKlines(pair, "1h", 2).lastOrNull()?.c
            strength = CurrencyStrength.ranked(AppGraph.hub.marketContext(pair, ExchangePolicy.LABEL).correlatedMarkets)
            strengthNote = if (strength.isEmpty()) "Currency strength needs the backend and its Bitget market data." else "Daily move of the Bitget GBPUSDUSDT perpetual."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            strengthNote = "Market data unavailable: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("FOREX DESK", color = BullCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(FxMarketHours.refusal(System.currentTimeMillis()) ?: "FX market open.", color = TextSecondary, fontSize = 10.sp)

            Text("Currency strength", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            strength.forEach { (currency, value) ->
                Text("$currency  ${"%+.2f%%".format(Locale.US, value)}", color = TextPrimary, fontSize = 11.sp)
            }
            Text(strengthNote, color = TextSecondary, fontSize = 10.sp)

            Text("Position size", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                deskPairs.forEach { p ->
                    TextButton(onClick = { chosen = p }) {
                        Text(ForexMarketUniverse.displayPair(p), color = if (p == pair) BullCyan else TextSecondary, fontSize = 11.sp)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Balance USDT", balance, Modifier.weight(1f)) { balance = it }
                NumberField("Risk %", risk, Modifier.weight(1f)) { risk = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Stop (pips)", stop, Modifier.weight(1f)) { stop = it }
                NumberField("Leverage", leverage, Modifier.weight(1f)) { leverage = it }
            }
            val sizing = if (pair == null) null else price?.let {
                FxPositionSizer.size(pair.substringBefore('.'), it, balance.toDoubleOrNull() ?: 0.0, risk.toDoubleOrNull() ?: 0.0,
                    stop.toDoubleOrNull() ?: 0.0, leverage.toIntOrNull() ?: 0)
            }
            if (sizing == null) {
                Text(if (pair == null) "Select a pair to size a position." else if (price == null) "Waiting for a live price." else "Enter positive values.", color = TextSecondary, fontSize = 10.sp)
            } else {
                val lots = sizing.lots?.let { " (${"%.3f".format(Locale.US, it)} lots)" } ?: ""
                Text("Size ${"%,.0f".format(Locale.US, sizing.notionalUsd)} USDT$lots", color = TextPrimary, fontSize = 12.sp)
                Text("Risk ${"%.2f".format(Locale.US, sizing.riskUsd)} • margin ${"%.2f".format(Locale.US, sizing.marginUsd)} • pip value ${"%.4f".format(Locale.US, sizing.pipValueUsd)} USDT",
                    color = TextSecondary, fontSize = 10.sp)
            }
        }
    }
}
