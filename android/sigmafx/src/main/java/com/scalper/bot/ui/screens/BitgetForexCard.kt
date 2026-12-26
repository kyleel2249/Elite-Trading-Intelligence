package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.data.ForexCfdInstrument
import com.scalper.bot.data.ForexCfdRepository
import com.scalper.bot.data.ForexCfdSnapshot
import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.data.InstrumentRepository
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.Ticker
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.ForexScanStatus
import com.scalper.bot.trading.PairSelection
import com.scalper.bot.trading.PairStore
import androidx.compose.runtime.collectAsState
import com.scalper.bot.trading.ForexPairSelection
import com.scalper.bot.trading.ForexPairStore
import com.scalper.bot.trading.DepartmentStore
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun BitgetForexCard() {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var snapshot by remember { mutableStateOf<ForexCfdSnapshot?>(null) }
    var perpTickers by remember { mutableStateOf<Map<String, Ticker>>(emptyMap()) }
    var status by remember { mutableStateOf("Connecting to Bitget forex market data...") }
    val selection=ForexPairStore.selection
    val perpSelection=PairStore.selection
    val catalogue by InstrumentRepository.all.collectAsState()
    val perps=ForexMarketUniverse.activeBitgetForexPerpetuals(catalogue).filter { it != "USDUSDT" }
    LaunchedEffect(Unit) {
        ForexPairStore.sync()
        InstrumentRepository.sync()
        while(true) {
            try {
                val fresh=ForexCfdRepository.snapshot()
                snapshot=fresh
                status=if(fresh.quotes.isNotEmpty()) "Live Bitget CFD quotes • updated ${java.text.SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(java.util.Date(fresh.fetchedAt))}" else "Forex catalogue loaded; Bitget CFD quotes are unavailable."
            } catch(e:Exception) {
                status=e.message?.take(110) ?: "Bitget Forex CFD market data unavailable."
            }
            try {
                perpTickers=MarketRepository.tickers(ExchangePolicy.LABEL).filter { ForexMarketUniverse.isBitgetForexPerpetual(it.symbol) }.associateBy { it.symbol }
            } catch(e:Exception) { /* keeps the last prices; rows say when none have loaded */ }
            delay(5_000)
        }
    }
    fun toggle(list:List<String>,symbol:String)=if(symbol in list) list-symbol else list+symbol
    fun matches(symbol:String,label:String,tradable:Boolean=true):Boolean {
        val q=query.trim().uppercase().replace("/","")
        val text=q.isBlank() || q in symbol.uppercase() || q in label.uppercase().replace("/","")
        val chosen=symbol in selection.all || symbol in perpSelection.all
        val legs=ForexMarketUniverse.legs(symbol)
        return text && when(filter) {
            "Major"->ForexMarketUniverse.isMajor(symbol)
            "Cross"->legs!=null && legs.first!="USD" && legs.second!="USD"
            "Tradable"->tradable
            "Selected"->chosen
            else->true
        }
    }
    val shownPerps=perps.filter { matches(it,ForexMarketUniverse.displayPair(it)) }
    val allCfds=snapshot?.instruments.orEmpty()
    val tradableCfds=allCfds.count { it.tradable }
    val instruments=allCfds.filter { matches(it.symbol,it.displayName+" "+it.category,it.tradable) }
    Surface(color=CardDark,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("FOREX • BITGET",color=Color(0xFFF0B90B),fontSize=12.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                TextButton(onClick={expanded=!expanded}) { Text(if(expanded) "Hide" else "Show") }
            }
            Text(status,color=if(snapshot?.quotes?.isNotEmpty()==true) BullCyan else TextSecondary,fontSize=10.sp)
            val perpScalp=perpSelection.scalping.count { ForexMarketUniverse.isBitgetForexPerpetual(it) }
            val perpDay=perpSelection.day.count { ForexMarketUniverse.isBitgetForexPerpetual(it) }
            Text("${perps.size} USDT forex perpetual(s) and ${allCfds.size} CFD pair(s) listed (${tradableCfds} open for new entries, ${allCfds.count { it.isCross }} crosses). " +
                "Scalp: ${selection.scalping.size+perpScalp} selected • Day: ${selection.day.size+perpDay} selected. " +
                "Each scan covers up to ${DepartmentStore.config.maxScalping} Scalp / ${DepartmentStore.config.maxDay} Day pairs, least recently scanned first, so every selected pair gets a turn.",
                color=TextSecondary,fontSize=10.sp)
            if(ForexPairStore.serverStatus.isNotBlank()) Text(ForexPairStore.serverStatus,color=TextSecondary,fontSize=10.sp)
            if(!expanded) return@Column
            OutlinedTextField(value=query,onValueChange={query=it},label={Text("Search forex pair")},singleLine=true,modifier=Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf("All","Major","Cross","Tradable","Selected").forEach { name -> ForexChip(name,filter==name) { filter=name } }
            }
            // --- Bitget USDT-margined forex perpetuals: tradable by the same Scalp and Day departments as every other perpetual.
            Text("USDT PERPETUALS",color=TextPrimary,fontSize=11.sp,fontWeight=FontWeight.Bold)
            if(perps.isEmpty()) Text("No forex perpetuals are in the loaded Bitget contract list yet.",color=TextSecondary,fontSize=11.sp)
            shownPerps.forEach { symbol ->
                val t=perpTickers[symbol]
                Column(Modifier.fillMaxWidth().padding(vertical=4.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(ForexMarketUniverse.displayPair(symbol),color=TextPrimary,fontSize=12.sp,fontWeight=FontWeight.Bold)
                            Text(symbol+(t?.fundingRate?.let { "  •  funding ${String.format(Locale.US,"%.4f",it*100)}%" } ?: ""),color=TextSecondary,fontSize=10.sp)
                        }
                        Column(horizontalAlignment=Alignment.End) {
                            Text(t?.let { String.format(Locale.US,"%.5f",it.last) } ?: "—",color=if(t!=null) BullCyan else TextSecondary,fontSize=12.sp,fontWeight=FontWeight.Bold)
                            Text(t?.change24hPct?.let { String.format(Locale.US,"%+.2f%% 24h",it) } ?: "No price",color=TextSecondary,fontSize=9.sp)
                        }
                    }
                    ForexScanStatus.note(symbol)?.let { Text(it,color=TextSecondary,fontSize=9.sp) }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        ForexChip("Scalp",symbol in perpSelection.scalping) { PairStore.update(PairSelection(toggle(perpSelection.scalping,symbol),perpSelection.day)) }
                        ForexChip("Day",symbol in perpSelection.day) { PairStore.update(PairSelection(perpSelection.scalping,toggle(perpSelection.day,symbol))) }
                    }
                }
            }
            if(shownPerps.isNotEmpty()) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                ForexChip("All Scalp",false) { PairStore.update(PairSelection((perpSelection.scalping+shownPerps).distinct(),perpSelection.day)) }
                ForexChip("All Day",false) { PairStore.update(PairSelection(perpSelection.scalping,(perpSelection.day+shownPerps).distinct())) }
                ForexChip("Clear",false) { PairStore.update(PairSelection(perpSelection.scalping-shownPerps.toSet(),perpSelection.day-shownPerps.toSet())) }
            }
            // --- Bitget CFD forex: the full account catalogue.
            Text("CFD PAIRS",color=TextPrimary,fontSize=11.sp,fontWeight=FontWeight.Bold)
            if(snapshot==null) Text("Loading the Bitget forex CFD catalogue...",color=TextSecondary,fontSize=11.sp)
            else if(allCfds.isEmpty()) Text("Bitget returned no forex CFD instruments for this account. Check the API key's CFD read permission and the CFD account.",color=TextSecondary,fontSize=11.sp)
            else if(instruments.isEmpty()) Text("No CFD pair matches this search or filter.",color=TextSecondary,fontSize=11.sp)
            instruments.forEach { instrument ->
                ForexInstrumentRow(instrument,snapshot,selection,
                    onScalp={ForexPairStore.update(ForexPairSelection(toggle(selection.scalping,instrument.symbol),selection.day))},
                    onDay={ForexPairStore.update(ForexPairSelection(selection.scalping,toggle(selection.day,instrument.symbol)))})
            }
            if(instruments.isNotEmpty()) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                // Bulk selection takes only pairs that can take new entries.
                val symbols=instruments.filter { it.tradable }.map { it.symbol }
                val shown=instruments.map { it.symbol }
                ForexChip("All Scalp",false) { ForexPairStore.update(ForexPairSelection((selection.scalping+symbols).distinct(),selection.day)) }
                ForexChip("All Day",false) { ForexPairStore.update(ForexPairSelection(selection.scalping,(selection.day+symbols).distinct())) }
                ForexChip("Clear",false) { ForexPairStore.update(ForexPairSelection(selection.scalping-shown.toSet(),selection.day-shown.toSet())) }
            }
        }
    }
}
@Composable
private fun ForexInstrumentRow(instrument:ForexCfdInstrument,snapshot:ForexCfdSnapshot?,selection:ForexPairSelection,onScalp:()->Unit,onDay:()->Unit) {
    val quote=snapshot?.quotes?.get(instrument.symbol)?.takeIf { System.currentTimeMillis()-it.quoteTime<=15_000L }
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(instrument.displayName,color=TextPrimary,fontSize=12.sp,fontWeight=FontWeight.Bold)
                    Text(instrument.symbol,color=TextSecondary,fontSize=9.sp)
                    if(instrument.isCross) Text("CROSS",color=Color(0xFFF0B90B),fontSize=8.sp,fontWeight=FontWeight.Bold)
                    if(!instrument.tradable) Text(if(instrument.tradingState=="close_only") "CLOSE-ONLY" else "NO NEW ENTRIES",color=Color(0xFFFF6B6B),fontSize=8.sp,fontWeight=FontWeight.Bold)
                }
                Text(if(quote!=null) "Bid ${format(quote.bid,instrument.digits)}  Ask ${format(quote.ask,instrument.digits)}" else "Waiting for quote...",color=TextSecondary,fontSize=10.sp)
            }
            Column(horizontalAlignment=Alignment.End) {
                Text(quote?.let{format(it.mid,instrument.digits)} ?: "—",color=if(quote!=null) BullCyan else TextSecondary,fontSize=12.sp,fontWeight=FontWeight.Bold)
                Text(quote?.let{"Spread ${format(it.spread,instrument.digits)}"} ?: "No quote",color=TextSecondary,fontSize=9.sp)
            }
        }
        ForexScanStatus.note(instrument.symbol)?.let { Text(it,color=TextSecondary,fontSize=9.sp) }
        instrument.note?.let { Text(it,color=TextSecondary,fontSize=9.sp) }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            val inScalp=instrument.symbol in selection.scalping
            val inDay=instrument.symbol in selection.day
            // A pair that cannot take new entries can still be deselected, never newly selected.
            if(instrument.tradable || inScalp) ForexChip("Scalp",inScalp,onScalp)
            if(instrument.tradable || inDay) ForexChip("Day",inDay,onDay)
            Text(instrument.tradeTime ?: "Market hours vary",color=TextSecondary,fontSize=9.sp,modifier=Modifier.padding(top=8.dp))
        }
    }
}
@Composable
private fun ForexChip(label:String,selected:Boolean,onClick:()->Unit) {
    Surface(color=SurfacePill,shape=RoundedCornerShape(6.dp),modifier=Modifier.clickable { onClick() }) {
        Text((if(selected) "✓ " else "")+label,color=if(selected) BullCyan else TextSecondary,fontSize=10.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(horizontal=10.dp,vertical=7.dp))
    }
}
private fun format(value:Double,digits:Int)=String.format(Locale.US,"%.${digits.coerceIn(2,8)}f",value)
