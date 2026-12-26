package com.scalper.bot.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.data.Kline
import com.scalper.bot.data.LiveTick
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.OrderBook
import com.scalper.bot.data.Ticker
import com.scalper.bot.trading.MarketCandle
import com.scalper.bot.trading.SessionAmdIntelligence
import com.scalper.bot.trading.OrderBookStrategy
import com.scalper.bot.engine.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.util.Locale
import com.scalper.bot.ui.theme.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarketScreen(onDeployToBot: (String, String, String) -> Unit = { _, _, _ -> }) {
    val topCategories = listOf("Favorites", "Forex")
    var selectedCategory by remember { mutableStateOf("Forex") }
    var selectedAsset by remember { mutableStateOf(com.scalper.bot.trading.TradingUniverse.defaultSymbols.first()) }
    var selectedBroker by remember { mutableStateOf("Bitget") }
    var selectedTimeframe by remember { mutableStateOf("1m") }
    var pairQuery by remember { mutableStateOf("") }

    var activeEngines by remember {
        mutableStateOf(
            setOf(
                EngineSuite.LIQUIDITY_FVG,
                EngineSuite.SMC_PRO,
                EngineSuite.GAINZ_V2,
                EngineSuite.GAINZ_ALPHA,
                EngineSuite.LIQ_INTEL
            )
        )
    }

    var enabledModules by remember {
        mutableStateOf(
            setOf(
                StrategyModule.SMC_CORE,
                StrategyModule.FVG,
                StrategyModule.LIQUIDITY_SWEEP,
                StrategyModule.BOS,
                StrategyModule.CHOCH,
                StrategyModule.MSS,
                StrategyModule.ORDER_BLOCK,
                StrategyModule.FVG_LIQ_CONFLUENCE,
                StrategyModule.VWAP,
                StrategyModule.EMA_20_50,
                StrategyModule.RSI,
                StrategyModule.STOCH_RSI,
                StrategyModule.MACD,
                StrategyModule.SUPPORT_RESISTANCE,
                StrategyModule.TRENDLINE,
                StrategyModule.ROLLING_24H_HL,
                StrategyModule.SESSION_HL_FORECAST,
                StrategyModule.ORDERBOOK_IMBALANCE
            )
        )
    }

    var activeSubPane by remember { mutableStateOf("RSI") }
    var showStrategySheet by remember { mutableStateOf(false) }
    var selectedCandleIdx by remember { mutableIntStateOf(-1) }
    var visibleChartBars by remember { mutableIntStateOf(60) }
    var chartOffsetBars by remember { mutableIntStateOf(0) }

    var klines by remember { mutableStateOf<List<Kline>>(emptyList()) }
    var ticker by remember { mutableStateOf<Ticker?>(null) }
    var book by remember { mutableStateOf<OrderBook?>(null) }
    var related by remember { mutableStateOf<List<RelatedQuote>>(emptyList()) }
    var mtf by remember { mutableStateOf("n/a") }
    var smt by remember { mutableStateOf("SMT: loading") }
    var corr by remember { mutableStateOf(0f) }
    var crossDelta by remember { mutableStateOf("n/a") }
    var feedStatus by remember { mutableStateOf("CONNECTING") }
    var available by remember { mutableStateOf<Set<String>>(emptySet()) }
    val feedSupported = selectedBroker.equals("Bitget", true)

    // Fast loop: candles, quote and depth for the selected market (backend first, direct exchange fallback).
    // The three requests run concurrently so one slow endpoint no longer delays the others, and failures back off
    // gradually instead of hammering a struggling endpoint. If candles stop arriving the feed is reported as STALE.
    LaunchedEffect(selectedAsset, selectedBroker, selectedTimeframe) {
        klines = emptyList(); ticker = null; book = null; selectedCandleIdx = -1; chartOffsetBars = 0
        if (!feedSupported) { feedStatus = "NO FEED"; return@LaunchedEffect }
        feedStatus = "CONNECTING"
        val asset = selectedAsset
        val broker = selectedBroker
        val tf = selectedTimeframe
        var lastGoodMs = 0L
        var misses = 0
        while (true) {
            val (k, t, b) = coroutineScope {
                val klinesDeferred = async { MarketRepository.klines(asset, broker, tf, 120) }
                val tickerDeferred = async { MarketRepository.ticker(asset, broker) }
                val bookDeferred = async { MarketRepository.orderBook(asset, broker, 10) }
                Triple(klinesDeferred.await(), tickerDeferred.await(), bookDeferred.await())
            }
            val now = System.currentTimeMillis()
            if (t != null) ticker = t
            if (b != null) book = b
            if (k.isNotEmpty()) {
                klines = k
                feedStatus = "LIVE"
                lastGoodMs = now
                misses = 0
            } else {
                misses++
                feedStatus = LiveTick.statusAfterMiss(klines.isNotEmpty(), lastGoodMs, now)
            }
            delay(if (k.isNotEmpty()) 2000L else (1500L * (misses + 1)).coerceAtMost(8000L))
        }
    }

    // Venue symbol list so only markets that really exist on the venue are offered.
    LaunchedEffect(selectedBroker) {
        available = if (feedSupported) MarketRepository.instruments(selectedBroker).filter { com.scalper.bot.data.ForexMarketUniverse.isBitgetForexPerpetual(it) }.toSet() else emptySet()
    }

    // Slow loop: multi-timeframe alignment, SMT divergence and correlation against a traded peer, and perpetual basis.
    LaunchedEffect(selectedAsset, selectedBroker) {
        if (!feedSupported) { related = emptyList(); mtf = "n/a"; smt = "n/a"; crossDelta = "n/a"; return@LaunchedEffect }
        val asset = selectedAsset
        val broker = selectedBroker
        // Sigmael Auto Trade trades a single instrument, so there is no peer market for SMT or correlation: no outside symbol is read.
        smt = "SMT: n/a (single instrument)"
        corr = 0f
        while (true) {
            coroutineScope {
                val tfDeferred = listOf("1m", "5m", "15m").map { tf ->
                    async { tf to MarketRepository.klines(asset, broker, tf, 80) }
                }
                val bitgetDeferred = async { MarketRepository.ticker(asset, "Bitget") }

                val tfSeries = tfDeferred.awaitAll()
                mtf = MarketIntel.mtfAlignment(tfSeries.map { (tf, series) ->
                    tf to MarketIntel.trendOf(LiveCandleAnalyzer.analyze(series))
                })
                val onBitget = bitgetDeferred.await()
                crossDelta = MarketIntel.perpBasis(onBitget?.last, onBitget?.indexPrice)
                related = listOfNotNull(
                    onBitget?.let { RelatedQuote(asset, "Perp • Bitget (Funding ${fundingText(it.fundingRate)})", "Bitget", it) }
                )
            }
            delay(15000)
        }
    }

    // The forming candle follows the live quote between kline refreshes, so the chart moves with the ticker API.
    val liveKlines = remember(klines, ticker) { LiveTick.merge(klines, ticker?.last) }
    val rawCandles = remember(liveKlines) { LiveCandleAnalyzer.analyze(liveKlines) }

    // Shared live session/AMD and order-flow assessments for the candle overlay and HUD.
    val sessionCandles = remember(liveKlines) { liveKlines.map { MarketCandle(it.t, it.o, it.h, it.l, it.c, it.v) } }
    val sessionAmd = remember(sessionCandles, ticker) { SessionAmdIntelligence.evaluate(sessionCandles) }
    val orderFlowAssessment = remember(book, ticker) { OrderBookStrategy.evaluate(book, ticker?.last) }

    val intelSnapshot = remember(ticker, book, mtf, smt, corr, crossDelta, rawCandles) {
        val last = rawCandles.lastOrNull()
        LiquidityIntelSnapshot(
            orderBookImbalancePct = (book?.imbalancePct() ?: 0.0).toFloat(),
            fundingRatePct = ((ticker?.fundingRate ?: 0.0) * 100.0).toFloat(),
            crossExchangeDelta = crossDelta,
            smtDivergenceStatus = smt,
            mtfAlignment = mtf,
            sessionBandForecast = last?.let { String.format(Locale.US, "ATR band: %.2f – %.2f", it.close - it.atr * 2.2f, it.close + it.atr * 2.2f) } ?: "n/a",
            correlationScore = corr
        )
    }

    val engineOutput = remember(rawCandles, activeEngines, enabledModules, intelSnapshot, sessionAmd, orderFlowAssessment) {
        val base = QuantitativeEngine.processMarketData(rawCandles, activeEngines, enabledModules, intelSnapshot)
        val taggedCandles = base.analyzedCandles.toMutableList()
        if (taggedCandles.isNotEmpty()) {
            val latest = taggedCandles.last()
            val amdTag = "AMD ${sessionAmd.phase} ${sessionAmd.direction}"
            val bookTag = "ORDER FLOW ${orderFlowAssessment.direction} ${String.format(Locale.US, "%+.1f", orderFlowAssessment.imbalancePct)}%"
            taggedCandles[taggedCandles.lastIndex] = latest.copy(strategyTags = (latest.strategyTags + amdTag + bookTag).distinct())
        }
        val amdLines = buildList {
            sessionAmd.asiaHigh?.let { add(StructureLine(0, (taggedCandles.size - 1).coerceAtLeast(0), it.toFloat(), "ASIA HIGH", false)) }
            sessionAmd.asiaLow?.let { add(StructureLine(0, (taggedCandles.size - 1).coerceAtLeast(0), it.toFloat(), "ASIA LOW", true)) }
        }
        base.copy(analyzedCandles = taggedCandles, structureLines = base.structureLines + amdLines)
    }

    val candles = engineOutput.analyzedCandles
    val hasCandles = candles.isNotEmpty()
    val activeCandle = if (selectedCandleIdx in candles.indices) candles[selectedCandleIdx] else (candles.lastOrNull() ?: EMPTY_CANDLE)
    val headlinePrice: Double? = ticker?.last ?: if (hasCandles) activeCandle.close.toDouble() else null

    // The same visible window the main chart draws, so the oscillator pane lines up with the candles above it.
    val visibleCount = visibleChartBars.coerceIn(20, 200)
    val visibleStart = (candles.size - visibleCount - chartOffsetBars).coerceIn(0, (candles.size - visibleCount).coerceAtLeast(0))
    val visibleCandles = candles.drop(visibleStart).take(visibleCount)

    // Brief tint on the headline price whenever a new quote moves it up or down.
    var prevPrice by remember { mutableStateOf<Double?>(null) }
    var tickFlash by remember { mutableIntStateOf(0) }
    val tickPrice = ticker?.last
    LaunchedEffect(tickPrice) {
        val previous = prevPrice
        prevPrice = tickPrice
        if (tickPrice != null && previous != null && tickPrice != previous) {
            tickFlash = if (tickPrice > previous) 1 else -1
            delay(450)
            tickFlash = 0
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgBlack)
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("$selectedAsset • $selectedBroker", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Surface(
                    color = CardDark,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.height(38.dp).clickable { showStrategySheet = true }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp)) {
                        Icon(Icons.Default.Tune, contentDescription = null, tint = Color(0xFFF0B90B), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("${enabledModules.size}/28", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Button(
                    onClick = { onDeployToBot(selectedAsset, selectedBroker, "GainzAlpha + SMC/FVG") },
                    colors = ButtonDefaults.buttonColors(containerColor = BullCyan, contentColor = BgBlack),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(15.dp))
                    Text("Scalp", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(topCategories) { cat ->
                    val isSelected = cat == selectedCategory
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable { selectedCategory = cat }
                    ) {
                        Text(
                            text = cat,
                            color = if (isSelected) TextPrimary else TextSecondary,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 14.sp
                        )
                        Spacer(Modifier.height(3.dp))
                        Box(Modifier.width(18.dp).height(2.5.dp).background(if (isSelected) TextPrimary else Color.Transparent))
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("Bitget").forEach { b ->
                    ChartChip(b, selectedBroker == b, BullCyan) { selectedBroker = b }
                }
            }
        }
        item {
            if (selectedCategory == "Forex") {
                OutlinedTextField(
                    value = pairQuery,
                    onValueChange = { pairQuery = it.uppercase(Locale.US) },
                    singleLine = true,
                    placeholder = { Text("Search forex pairs", color = TextSecondary, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = CardDark,
                        unfocusedContainerColor = CardDark,
                        focusedBorderColor = BullCyan,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )
                Text("${available.size} forex perpetual contracts • $selectedBroker", color = TextSecondary, fontSize = 10.sp)
            }
            val symbols = (if (selectedCategory == "Forex") available.sorted() else categorySymbols(selectedCategory).filter { available.isEmpty() || it in available })
                .filter { it.contains(pairQuery.trim(), ignoreCase = true) }
            if (symbols.isEmpty()) {
                Text("No matching contract in $selectedCategory.", color = TextSecondary, fontSize = 11.sp)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(symbols) { sym ->
                        ChartChip(sym, selectedAsset == sym, BullCyan) { selectedAsset = sym }
                    }
                }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(EngineSuite.entries) { engine ->
                    val isActive = engine in activeEngines
                    Surface(
                        color = if (isActive) SurfacePill else CardDark,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.clickable {
                            activeEngines = if (isActive) activeEngines - engine else activeEngines + engine
                        }
                    ) {
                        Text(
                            text = engine.tag,
                            color = if (isActive) BullCyan else TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        if (EngineSuite.LIQ_INTEL in activeEngines) {
            item {
                Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("LIQUIDITY MARKET INTELLIGENCE", color = Color(0xFFF0B90B), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text("MTF: ${intelSnapshot.mtfAlignment}", color = BullCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            IntelMetric("OB Imbalance", String.format(Locale.US, "%+.1f%%", intelSnapshot.orderBookImbalancePct), intelSnapshot.orderBookImbalancePct >= 0f)
                            IntelMetric("Funding", String.format(Locale.US, "%+.4f%%", intelSnapshot.fundingRatePct), true)
                            IntelMetric("RVOL / ATR", if (hasCandles) String.format(Locale.US, "%.2fx / %.2f", activeCandle.rvol, activeCandle.atr) else "—", true)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            IntelMetric("SESSION / AMD", "${sessionAmd.session} • ${sessionAmd.phase}", sessionAmd.phase == com.scalper.bot.trading.AmdPhase.DISTRIBUTION)
                            IntelMetric("BOOK BIAS", "${orderFlowAssessment.direction} • ${String.format(Locale.US, "%+.1f%%", orderFlowAssessment.imbalancePct)}", orderFlowAssessment.direction != com.scalper.bot.trading.SetupDirection.SHORT)
                            IntelMetric("BOOK QUALITY", "${orderFlowAssessment.quality}/100", orderFlowAssessment.executable)
                        }
                        Text(sessionAmd.explanation, color = TextSecondary, fontSize = 10.sp)
                        Text("Order book: ${orderFlowAssessment.warning}", color = if (orderFlowAssessment.executable) BullCyan else BearRed, fontSize = 10.sp)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(intelSnapshot.smtDivergenceStatus, color = TextSecondary, fontSize = 10.sp, modifier = Modifier.weight(1f))
                            Text(intelSnapshot.sessionBandForecast, color = TextSecondary, fontSize = 10.sp)
                        }
                        Text("${intelSnapshot.crossExchangeDelta} • Peer corr ${String.format(Locale.US, "%+.2f", intelSnapshot.correlationScore)}", color = TextSecondary, fontSize = 10.sp)
                    }
                }
            }
        }

        item {
            Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(selectedAsset, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                Spacer(Modifier.width(6.dp))
                                Surface(color = SurfacePill, shape = RoundedCornerShape(4.dp)) {
                                    Text(
                                        if (hasCandles) "Score ${activeCandle.confidenceScore}%" else feedStatus,
                                        color = BullCyan,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                FeedPulseDot(feedStatus)
                            }
                            Text(
                                if (hasCandles) String.format(Locale.US, "O:%.2f H:%.2f L:%.2f C:%.2f • %s", activeCandle.open, activeCandle.high, activeCandle.low, activeCandle.close, feedStatus)
                                else when (feedStatus) {
                                    "NO FEED" -> "No public market feed for $selectedBroker"
                                    "OFFLINE" -> "Live feed unreachable, retrying automatically"
                                    else -> "Connecting to live market data…"
                                },
                                color = if (feedStatus == "STALE") Color(0xFFF0B90B) else TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                headlinePrice?.let { quoteText(it) } ?: "—",
                                color = if (!hasCandles || activeCandle.close >= activeCandle.open) BullCyan else BearRed,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                modifier = Modifier
                                    .background(
                                        when (tickFlash) {
                                            1 -> BullCyan.copy(alpha = 0.22f)
                                            -1 -> BearRed.copy(alpha = 0.22f)
                                            else -> Color.Transparent
                                        },
                                        RoundedCornerShape(4.dp)
                                    )
                                    .padding(horizontal = 4.dp)
                            )
                            Text(if (hasCandles) String.format(Locale.US, "VWAP: %.2f", activeCandle.vwap) else "VWAP: —", color = Color(0xFF3861FB), fontSize = 10.sp)
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf("1m", "3m", "5m", "15m", "1h").forEach { tf ->
                                ChartChip(tf, selectedTimeframe == tf, TextPrimary) { selectedTimeframe = tf }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            ChartChip("FVG/OB", StrategyModule.FVG in enabledModules, BullCyan) {
                                enabledModules = toggleModule(enabledModules, StrategyModule.FVG)
                                enabledModules = toggleModule(enabledModules, StrategyModule.ORDER_BLOCK)
                            }
                            ChartChip("EMA", StrategyModule.EMA_20_50 in enabledModules, Color(0xFFF0B90B)) {
                                enabledModules = toggleModule(enabledModules, StrategyModule.EMA_20_50)
                            }
                            ChartChip("VWAP", StrategyModule.VWAP in enabledModules, Color(0xFF3861FB)) {
                                enabledModules = toggleModule(enabledModules, StrategyModule.VWAP)
                            }
                            ChartChip("BB", StrategyModule.BOLLINGER_BANDS in enabledModules, Color(0xFFA855F7)) {
                                enabledModules = toggleModule(enabledModules, StrategyModule.BOLLINGER_BANDS)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("VISIBLE CANDLES", color = TextSecondary, fontSize = 10.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf(30, 60, 90, 120).forEach { count ->
                                ChartChip("$count", visibleChartBars == count, BullCyan) { visibleChartBars = count }
                            }
                        }
                    }
                    AdvancedQuantCanvas(
                        output = engineOutput,
                        enabledModules = enabledModules,
                        visibleBars = visibleChartBars,
                        offsetBars = chartOffsetBars,
                        onChartGesture = { panX, zoom, width ->
                            if (width > 0f) {
                                val maxOffset = (candles.size - visibleChartBars).coerceAtLeast(0)
                                if (kotlin.math.abs(panX) > 1f) {
                                    // Drag right to inspect older candles; drag left to return toward live.
                                    chartOffsetBars = (chartOffsetBars + (panX / width * visibleChartBars).roundToInt()).coerceIn(0, maxOffset)
                                }
                                if (zoom.isFinite() && zoom > 0f && kotlin.math.abs(zoom - 1f) > 0.015f) {
                                    visibleChartBars = (visibleChartBars / zoom).roundToInt().coerceIn(20, 200)
                                    chartOffsetBars = chartOffsetBars.coerceIn(0, (candles.size - visibleChartBars).coerceAtLeast(0))
                                }
                            }
                        },
                        onCandleTapped = { selectedCandleIdx = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp)
                    )

                    val maxChartOffset = (candles.size - visibleChartBars).coerceAtLeast(0)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("OLDER", color = TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        Slider(
                            value = (maxChartOffset - chartOffsetBars.coerceIn(0, maxChartOffset)).toFloat(),
                            onValueChange = { chartOffsetBars = (maxChartOffset - it.roundToInt()).coerceIn(0, maxChartOffset) },
                            valueRange = 0f..maxChartOffset.coerceAtLeast(1).toFloat(),
                            enabled = maxChartOffset > 0,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "LIVE",
                            color = if (chartOffsetBars == 0) BullCyan else TextSecondary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { chartOffsetBars = 0 }
                        )
                    }

                    Surface(color = Color(0xFF111317), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("CANDLE INTELLIGENCE • " + activeCandle.time, color = TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text("BULL " + activeCandle.bullishScore + "  /  BEAR " + activeCandle.bearishScore, color = if (activeCandle.bullishScore >= activeCandle.bearishScore) BullCyan else BearRed, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            Text(
                                "O " + quoteText(activeCandle.open.toDouble()) + "  H " + quoteText(activeCandle.high.toDouble()) +
                                    "  L " + quoteText(activeCandle.low.toDouble()) + "  C " + quoteText(activeCandle.close.toDouble()),
                                color = TextSecondary, fontSize = 10.sp
                            )
                            Text(
                                "EMA20 " + quoteText(activeCandle.ema20.toDouble()) + " • EMA50 " + quoteText(activeCandle.ema50.toDouble()) +
                                    " • VWAP " + quoteText(activeCandle.vwap.toDouble()),
                                color = Color(0xFFF0B90B), fontSize = 10.sp
                            )
                            Text(
                                "BB U " + quoteText(activeCandle.bbUpper.toDouble()) + " • BB L " + quoteText(activeCandle.bbLower.toDouble()),
                                color = Color(0xFFA855F7), fontSize = 10.sp
                            )
                            Text(
                                "RSI " + "%.1f".format(Locale.US, activeCandle.rsi) + " • Stoch " + "%.1f".format(Locale.US, activeCandle.stochRsiK) +
                                    " • MACD " + "%.5f".format(Locale.US, activeCandle.macdHist),
                                color = TextSecondary, fontSize = 10.sp
                            )
                            Text(
                                "RVOL " + "%.2f".format(Locale.US, activeCandle.rvol) + "x • ATR " + quoteText(activeCandle.atr.toDouble()) +
                                    " • OBV " + "%.0f".format(Locale.US, activeCandle.obv),
                                color = TextSecondary, fontSize = 10.sp
                            )
                            if (activeCandle.strategyTags.isEmpty()) {
                                Text("No active strategy evidence on this candle. Enable modules in the strategy matrix.", color = TextSecondary, fontSize = 10.sp)
                            } else {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    items(activeCandle.strategyTags) { tag ->
                                        Surface(color = SurfacePill, shape = RoundedCornerShape(5.dp)) {
                                            Text(tag, color = if (tag.endsWith("+") || tag.contains("BULL") || tag.contains("BUY")) BullCyan else if (tag.endsWith("-") || tag.contains("BEAR") || tag.contains("SELL")) BearRed else TextPrimary,
                                                fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                                        }
                                    }
                                }
                            }
                            Text("Tap any candlestick to inspect its indicator values and engine evidence.", color = TextSecondary, fontSize = 9.sp)
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("RSI", "STOCH", "MACD", "OBV", "ATR").forEach { pane ->
                            ChartChip(pane, activeSubPane == pane, BullCyan) { activeSubPane = pane }
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    OscillatorSubPane(
                        candles = visibleCandles,
                        mode = activeSubPane,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(96.dp)
                    )
                }
            }
        }

        item {
            Text("Cross-Exchange & Correlated Markets (#15, #28)", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (related.isEmpty()) {
                    Text(if (feedSupported) "Loading cross-exchange quotes…" else "No public feed for $selectedBroker.", color = TextSecondary, fontSize = 11.sp)
                }
                related.forEach { q ->
                    RelatedRow(q.symbol, q.sub, quoteText(q.ticker.last), q.ticker.change24hPct?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "—", (q.ticker.change24hPct ?: 0.0) >= 0.0) {
                        selectedAsset = q.symbol; selectedBroker = q.broker
                    }
                }
            }
        }
    }

    if (showStrategySheet) {
        ModalBottomSheet(
            onDismissRequest = { showStrategySheet = false },
            containerColor = CardDark
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Text("28 Strategies & Indicators Matrix", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("Toggle modules active in the live candlestick & scalping engine", color = TextSecondary, fontSize = 12.sp)
                }
                StrategyCategory.entries.forEach { cat ->
                    item {
                        Text(cat.title, color = BullCyan, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                    val modulesInCat = StrategyModule.entries.filter { it.category == cat }
                    items(modulesInCat) { mod ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable {
                                enabledModules = toggleModule(enabledModules, mod)
                            }.padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${mod.id}. ${mod.title}", color = TextPrimary, fontSize = 13.sp)
                            Switch(
                                checked = mod in enabledModules,
                                onCheckedChange = { enabledModules = toggleModule(enabledModules, mod) },
                                colors = SwitchDefaults.colors(checkedTrackColor = BullCyan, checkedThumbColor = Color.White)
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
fun AdvancedQuantCanvas(
    output: QuantitativeEngine.EngineOutput,
    enabledModules: Set<StrategyModule>,
    visibleBars: Int = 60,
    offsetBars: Int = 0,
    onChartGesture: (Float, Float, Float) -> Unit = { _, _, _ -> },
    onCandleTapped: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val allCandles = output.analyzedCandles
    val barCount = visibleBars.coerceIn(20, 200)
    val firstVisible = (allCandles.size - barCount - offsetBars).coerceIn(0, (allCandles.size - barCount).coerceAtLeast(0))
    val candles = allCandles.drop(firstVisible).take(barCount).filter {
        it.open.isFinite() && it.high.isFinite() && it.low.isFinite() && it.close.isFinite() &&
            it.open > 0f && it.high >= max(it.open, it.close) && it.low <= min(it.open, it.close) && it.low > 0f
    }

    // Gesture handlers must outlive data refreshes: keying pointerInput on the (rebuilt-every-refresh) candle list restarted
    // the detectors on every live update and interrupted drags. The handlers read the latest values through these states.
    val latestTap by rememberUpdatedState(onCandleTapped)
    val latestGesture by rememberUpdatedState(onChartGesture)
    val latestFirstVisible by rememberUpdatedState(firstVisible)
    val latestCount by rememberUpdatedState(candles.size)
    val latestLastIndex by rememberUpdatedState(allCandles.lastIndex)

    if (candles.isEmpty()) {
        Box(modifier = modifier.background(BgBlack, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            Text("Waiting for valid OHLC market data…", color = TextSecondary, fontSize = 12.sp)
        }
        return
    }
    Canvas(modifier = modifier.background(BgBlack, RoundedCornerShape(8.dp)).pointerInput(Unit) {
        detectTapGestures { offset ->
            // Same plot width the candles are drawn with (the price axis is excluded), so taps land on the right candle.
            val plotRightPx = (size.width - 70f).coerceAtLeast(size.width * 0.70f)
            val slot = plotRightPx / latestCount.coerceAtLeast(1)
            val idx = (offset.x / slot).toInt().coerceIn(0, (latestCount - 1).coerceAtLeast(0))
            latestTap((latestFirstVisible + idx).coerceIn(0, latestLastIndex.coerceAtLeast(0)))
        }
    }.pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ -> latestGesture(pan.x, zoom, size.width.toFloat()) }
    }) {
        var minP = candles.minOf { it.low }
        var maxP = candles.maxOf { it.high }
        val baseRange = (maxP - minP).coerceAtLeast(kotlin.math.abs(maxP) * 0.0005f).coerceAtLeast(0.000001f)
        val overlays = buildList {
            candles.forEach { c ->
                if (StrategyModule.EMA_20_50 in enabledModules) { add(c.ema20); add(c.ema50) }
                if (StrategyModule.VWAP in enabledModules) add(c.vwap)
                if (StrategyModule.BOLLINGER_BANDS in enabledModules) { add(c.bbUpper); add(c.bbLower) }
            }
        }.filter { it.isFinite() && it > 0f && it in (minP - baseRange * 0.5f)..(maxP + baseRange * 0.5f) }
        if (overlays.isNotEmpty()) {
            minP = min(minP, overlays.minOrNull() ?: minP)
            maxP = max(maxP, overlays.maxOrNull() ?: maxP)
        }
        val range = (maxP - minP).coerceAtLeast(0.000001f)
        val paddedMin = minP - range * 0.10f
        val paddedMax = maxP + range * 0.10f
        val topY = size.height * 0.04f
        val bottomY = size.height * 0.96f
        val priceAxisWidth = 70f
        val plotRight = (size.width - priceAxisWidth).coerceAtLeast(size.width * 0.70f)
        fun yOf(price: Float): Float = (bottomY - (price - paddedMin) / (paddedMax - paddedMin) * (bottomY - topY)).coerceIn(topY, bottomY)
        val slotW = plotRight / candles.size.coerceAtLeast(1)
        val bodyW = (slotW * 0.68f).coerceIn(3f, 16f)
        val lastVisible = firstVisible + candles.size - 1
        drawRect(Color(0xFF111317), Offset(plotRight, 0f), Size(size.width - plotRight, size.height))
        drawLine(Color.White.copy(alpha = 0.12f), Offset(plotRight, 0f), Offset(plotRight, size.height), 1f)
        val axisPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(174, 181, 191)
            textSize = 10f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.NORMAL)
            textAlign = android.graphics.Paint.Align.LEFT
        }
        fun priceLabel(value: Float): String = when {
            value >= 10000f -> String.format(Locale.US, "%,.1f", value)
            value >= 100f -> String.format(Locale.US, "%,.2f", value)
            value >= 1f -> String.format(Locale.US, "%.4f", value)
            value >= 0.01f -> String.format(Locale.US, "%.5f", value)
            else -> String.format(Locale.US, "%.7f", value)
        }
        for (i in 0..5) {
            val y = topY + (bottomY - topY) * i / 5f
            val price = paddedMax - (paddedMax - paddedMin) * i / 5f
            drawLine(Color.White.copy(alpha = 0.075f), Offset(0f, y), Offset(plotRight, y), 1f)
            drawContext.canvas.nativeCanvas.drawText(priceLabel(price), plotRight + 6f, y + 3.5f, axisPaint)
        }
        output.fvgAndObZones.forEach { zone ->
            if (zone.endIndex < firstVisible || zone.startIndex > lastVisible) return@forEach
            val left = (zone.startIndex - firstVisible).coerceAtLeast(0)
            val right = (zone.endIndex - firstVisible + 1).coerceAtMost(candles.size)
            val col = if (zone.isBullish) BullCyan else BearRed
            val upper = max(zone.topPrice, zone.bottomPrice)
            val lower = min(zone.topPrice, zone.bottomPrice)
            drawRect(col.copy(alpha = if (zone.isFvg) 0.12f else 0.20f), Offset(left * slotW, yOf(upper)),
                Size(((right - left) * slotW).coerceAtLeast(2f), (yOf(lower) - yOf(upper)).coerceAtLeast(2f)))
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
        output.structureLines.forEach { line ->
            if (line.endIndex < firstVisible || line.startIndex > lastVisible || !line.price.isFinite() || line.price <= 0f) return@forEach
            val x1 = (line.startIndex - firstVisible).coerceAtLeast(0) * slotW
            val x2 = (line.endIndex - firstVisible + 1).coerceAtMost(candles.size) * slotW
            drawLine((if (line.isBullish) BullCyan else BearRed).copy(alpha = 0.55f), Offset(x1, yOf(line.price)), Offset(x2.coerceAtMost(plotRight), yOf(line.price)), 1.4f, pathEffect = dash)
        }
        output.supportLevels.filter { it.isFinite() && it > 0f }.forEach { drawLine(BullCyan.copy(alpha = 0.35f), Offset(0f, yOf(it)), Offset(plotRight, yOf(it)), 1.4f) }
        output.resistanceLevels.filter { it.isFinite() && it > 0f }.forEach { drawLine(BearRed.copy(alpha = 0.35f), Offset(0f, yOf(it)), Offset(plotRight, yOf(it)), 1.4f) }

        val ema20 = Path(); val ema50 = Path(); val vwap = Path(); val bbUp = Path(); val bbLow = Path()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            textAlign = android.graphics.Paint.Align.CENTER
        }
        var lastLabel = -100
        var lastLabelY = Float.NaN
        candles.forEachIndexed { i, c ->
            val x = i * slotW + slotW / 2f
            val color = if (c.close >= c.open) BullCyan else BearRed
            drawLine(color, Offset(x, yOf(c.high)), Offset(x, yOf(c.low)), 1.6f)
            val bodyTop = yOf(max(c.open, c.close))
            val bodyBottom = yOf(min(c.open, c.close))
            drawRect(color, Offset(x - bodyW / 2f, bodyTop), Size(bodyW, (bodyBottom - bodyTop).coerceAtLeast(2.5f)))
            if (c.strategyTags.isNotEmpty()) {
                val bullish = c.bullishScore >= c.bearishScore
                val markerY = (if (bullish) yOf(c.low) + 8f else yOf(c.high) - 8f).coerceIn(topY + 5f, bottomY - 5f)
                drawCircle(if (bullish) BullCyan else BearRed, radius = 3.2f, center = Offset(x, markerY))
                if (c.strategyTags.size > 1) {
                    paint.textSize = 8f
                    paint.color = android.graphics.Color.WHITE
                    drawContext.canvas.nativeCanvas.drawText(c.strategyTags.size.toString(), x + 6f, markerY + 3f, paint)
                    paint.textSize = 10f
                }
            }
            if (c.signal != TradeSignalType.NONE && i - lastLabel >= 6) {
                val buy = c.signal in setOf(TradeSignalType.BUY, TradeSignalType.ALPHA_BUY, TradeSignalType.LIQ_SWEEP_LONG)
                val label = when (c.signal) {
                    TradeSignalType.ALPHA_BUY -> "ALPHA+"
                    TradeSignalType.ALPHA_SELL -> "ALPHA-"
                    TradeSignalType.BUY -> "BUY"
                    TradeSignalType.SELL -> "SELL"
                    TradeSignalType.LIQ_SWEEP_LONG -> "SWEEP"
                    else -> ""
                }
                val y = (if (buy) yOf(c.low) + 13f else yOf(c.high) - 6f).coerceIn(topY + 10f, bottomY - 3f)
                if (label.isNotEmpty() && (!lastLabelY.isFinite() || kotlin.math.abs(y - lastLabelY) > 15f)) {
                    paint.color = if (buy) android.graphics.Color.rgb(0, 192, 135) else android.graphics.Color.rgb(246, 70, 93)
                    drawContext.canvas.nativeCanvas.drawText(label, x, y, paint)
                    lastLabel = i
                    lastLabelY = y
                }
            }
            val first = i == 0
            fun add(path: Path, value: Float) {
                if (value.isFinite() && value > 0f && value in (paddedMin - range)..(paddedMax + range)) {
                    if (first) path.moveTo(x, yOf(value)) else path.lineTo(x, yOf(value))
                }
            }
            add(ema20, c.ema20); add(ema50, c.ema50); add(vwap, c.vwap); add(bbUp, c.bbUpper); add(bbLow, c.bbLower)
        }
        if (StrategyModule.EMA_20_50 in enabledModules) {
            drawPath(ema20, Color(0xFFF0B90B), style = Stroke(1.8f))
            drawPath(ema50, Color(0xFFEC4899), style = Stroke(1.8f))
        }
        if (StrategyModule.VWAP in enabledModules) drawPath(vwap, Color(0xFF3861FB), style = Stroke(1.8f))
        if (StrategyModule.BOLLINGER_BANDS in enabledModules) {
            drawPath(bbUp, Color(0xFFA855F7), style = Stroke(1.3f))
            drawPath(bbLow, Color(0xFFA855F7), style = Stroke(1.3f))
        }

        // Current traded price is highlighted on both the plot and the readable price scale.
        val lastPrice = candles.last().close
        if (lastPrice.isFinite() && lastPrice > 0f) {
            val liveY = yOf(lastPrice)
            drawLine(BullCyan.copy(alpha = 0.85f), Offset(0f, liveY), Offset(plotRight, liveY), 1.2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f))
            val livePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(0, 192, 135)
                textSize = 10f
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                textAlign = android.graphics.Paint.Align.LEFT
            }
            val label = priceLabel(lastPrice)
            drawContext.canvas.nativeCanvas.drawRoundRect(
                plotRight + 3f, liveY - 9f, size.width - 2f, liveY + 9f, 4f, 4f, livePaint.apply { alpha = 255 }
            )
            livePaint.color = android.graphics.Color.WHITE
            drawContext.canvas.nativeCanvas.drawText(label, plotRight + 7f, liveY + 3.5f, livePaint)
        }
    }
}

@Composable
fun OscillatorSubPane(candles: List<CandleAnalysis>, mode: String, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.background(BgBlack, RoundedCornerShape(6.dp))) {
        if (candles.isEmpty()) return@Canvas
        val slotW = size.width / candles.size
        val path = Path()

        when (mode) {
            "RSI", "STOCH" -> {
                drawLine(BearRed.copy(0.35f), Offset(0f, size.height * 0.3f), Offset(size.width, size.height * 0.3f), 1.5f)
                drawLine(BullCyan.copy(0.35f), Offset(0f, size.height * 0.7f), Offset(size.width, size.height * 0.7f), 1.5f)
                candles.forEachIndexed { i, c ->
                    val v = if (mode == "RSI") c.rsi else c.stochRsiK
                    val x = i * slotW + slotW / 2f
                    val y = size.height - (v.coerceIn(0f, 100f) / 100f) * size.height
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, if (mode == "RSI") BullCyan else Color(0xFFF0B90B), style = Stroke(2.2f))
            }
            "MACD" -> {
                val midY = size.height / 2f
                candles.forEachIndexed { i, c ->
                    val x = i * slotW + slotW * 0.25f
                    val barH = (c.macdHist * 12f).coerceIn(-midY, midY)
                    drawRect(
                        color = if (c.macdHist >= 0) BullCyan else BearRed,
                        topLeft = Offset(x, if (barH >= 0) midY - barH else midY),
                        size = Size(slotW * 0.5f, kotlin.math.abs(barH).coerceAtLeast(2f))
                    )
                }
            }
            "OBV", "ATR" -> {
                val vals = candles.map { if (mode == "OBV") it.obv else it.atr }
                val minV = vals.min(); val maxV = vals.max()
                val r = (maxV - minV).coerceAtLeast(0.01f)
                vals.forEachIndexed { i, v ->
                    val x = i * slotW + slotW / 2f
                    val y = size.height - ((v - minV) / r) * size.height
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Color(0xFF3861FB), style = Stroke(2.2f))
            }
        }
    }
}

/** Pulsing status dot: green and breathing while LIVE, amber while connecting or STALE, red when offline. */
@Composable
private fun FeedPulseDot(status: String) {
    val color = when (status) {
        "LIVE" -> BullCyan
        "STALE", "CONNECTING" -> Color(0xFFF0B90B)
        else -> BearRed
    }
    val pulse = rememberInfiniteTransition(label = "feedPulse")
    val breathing by pulse.animateFloat(
        initialValue = if (status == "LIVE") 0.35f else 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "feedPulseAlpha"
    )
    Box(Modifier.size(8.dp).alpha(breathing).background(color, CircleShape))
}

@Composable
private fun IntelMetric(label: String, value: String, isPositive: Boolean) {
    Column {
        Text(label, color = TextSecondary, fontSize = 10.sp)
        Text(value, color = if (isPositive) BullCyan else BearRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ChartChip(label: String, selected: Boolean, activeColor: Color, onClick: () -> Unit) {
    Surface(
        color = if (selected) SurfacePill else Color.Transparent,
        shape = RoundedCornerShape(5.dp),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = label,
            color = if (selected) activeColor else TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun RelatedRow(symbol: String, sub: String, price: String, chg: String, pos: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(symbol, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(sub, color = TextSecondary, fontSize = 11.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(price, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(chg, color = if (pos) BullCyan else BearRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun toggleModule(set: Set<StrategyModule>, mod: StrategyModule): Set<StrategyModule> {
    return if (mod in set) set - mod else set + mod
}

private data class RelatedQuote(val symbol: String, val sub: String, val broker: String, val ticker: Ticker)

private val EMPTY_CANDLE = CandleAnalysis("--", 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 50f, 50f, 0f, 0f, 0f, 1f)

private fun categorySymbols(category: String): List<String> = when (category) {
    "Favorites" -> com.scalper.bot.trading.TradingUniverse.symbols
    "Forex" -> com.scalper.bot.trading.TradingUniverse.symbols
    else -> emptyList()
}

private fun quoteText(p: Double): String = when {
    p >= 1000.0 -> String.format(Locale.US, "%,.2f", p)
    p >= 1.0 -> String.format(Locale.US, "%.4f", p)
    else -> String.format(Locale.US, "%.6f", p)
}

private fun fundingText(f: Double?): String = f?.let { String.format(Locale.US, "%+.4f%%", it * 100.0) } ?: "n/a"
