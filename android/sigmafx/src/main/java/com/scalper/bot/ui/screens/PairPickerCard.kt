package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.data.InstrumentRepository
import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.trading.PairSelection
import com.scalper.bot.trading.PairStore
import com.scalper.bot.trading.TradingDept
import com.scalper.bot.trading.TradingUniverse
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary

private const val SHOWN = 30

/** Selected pairs first, then the suggested ones, then the rest; filtered by [query]. */
internal fun pickerRows(selected: List<String>, suggested: List<String>, listed: List<String>, query: String): List<String> {
    val q = query.trim().uppercase()
    val ordered = (selected + suggested.filter { listed.isEmpty() || it in listed } + listed.sorted()).distinct()
    return if (q.isEmpty()) ordered else ordered.filter { q in it }
}

@Composable
private fun Tick(text: String, on: Boolean, onClick: () -> Unit) {
    Surface(color = SurfacePill, shape = RoundedCornerShape(6.dp), modifier = Modifier.clickable(role = Role.Checkbox) { onClick() }) {
        Text((if (on) "✓ " else "") + text, color = if (on) BullCyan else TextSecondary, fontSize = 11.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
    }
}

/** Choose only Forex-linked Bitget contracts for the legacy perpetual execution route. */
@Composable
fun PairPickerCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val selection = PairStore.selection
    val instruments by InstrumentRepository.all.collectAsState()
    LaunchedEffect(open) { if (open) InstrumentRepository.sync() }

    fun toggle(list: List<String>, symbol: String) = if (symbol in list) list - symbol else list + symbol

    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("FOREX PAIRS TO TRADE", color = Color(0xFFF0B90B), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { open = !open }) { Text(if (open) "Done" else "Choose pairs") }
            }
            Text("Trading: ${selection.all.joinToString(" · ") { it.removeSuffix("USDT") }.ifEmpty { "nothing (no pair selected)" }}", color = BullCyan, fontSize = 11.sp)
            if (PairStore.serverStatus.isNotEmpty()) Text(PairStore.serverStatus, color = TextSecondary, fontSize = 10.sp)
            if (!open) return@Column

            Text("Up to ${TradingUniverse.MAX_PER_DEPARTMENT} per department. Open positions on unticked pairs are still managed. " +
                "Added pairs must pass the promotion gate before Live department orders. Thin markets can fill far from the shown price.",
                color = TextSecondary, fontSize = 10.sp)
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search pair") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val listed = instruments.filter { it.exchange == "bitget" && ForexMarketUniverse.isBitgetForexPerpetual(it.symbol) }.map { it.symbol }
            if (listed.isEmpty()) Text("Loading the Bitget pair list...", color = TextSecondary, fontSize = 11.sp)
            val rows = pickerRows(selection.all, TradingDept.DAY.suggested, listed, query)
            rows.take(SHOWN).forEach { symbol ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(symbol.removeSuffix("USDT") + " / USDT", color = TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Tick("Scalp", symbol in selection.scalping) { PairStore.update(PairSelection(toggle(selection.scalping, symbol), selection.day)) }
                    Tick("Day", symbol in selection.day) { PairStore.update(PairSelection(selection.scalping, toggle(selection.day, symbol))) }
                }
            }
            if (rows.size > SHOWN) Text("${rows.size - SHOWN} more. Search to narrow the list.", color = TextSecondary, fontSize = 10.sp)
            Row {
                TextButton(onClick = { PairStore.update(TradingUniverse.defaultSelection) }) { Text("Clear to Forex-only defaults") }
                TextButton(onClick = { PairStore.update(PairSelection(emptyList(), emptyList())) }) { Text("Clear all") }
            }
        }
    }
}
