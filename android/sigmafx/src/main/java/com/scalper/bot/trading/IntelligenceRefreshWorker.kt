package com.scalper.bot.trading

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.TradingModeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class IntelligenceRefreshStatus(
    val state: String = "STARTING",
    val message: String = "Preparing independent market data refresh.",
    val symbol: String = "GBPUSDUSDT",
    val exchange: String = "Bitget",
    val candles: Int = 0,
    val peers: Int = 0,
    val lastAttemptAt: Long = 0L,
    val lastSuccessAt: Long = 0L,
    val consecutiveFailures: Int = 0
)

/** Independent read-only Intel pipeline; never submits or modifies orders. */
object IntelligenceRefreshWorker {
    private const val REFRESH_INTERVAL_MS = 30_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null
    private var refreshJob: Job? = null
    @Volatile private var preferredSymbol: String? = null
    @Volatile private var preferredExchange: String? = null

    var status by mutableStateOf(IntelligenceRefreshStatus())
        private set

    @Synchronized
    fun start(context: Context) {
        if (loop?.isActive == true) return
        com.scalper.bot.data.InstrumentRepository.init(context.applicationContext)
        loop = scope.launch {
            while (isActive) {
                refreshNow()
                delay(REFRESH_INTERVAL_MS)
            }
        }
    }

    /** Follow the pair currently selected on the Trade screen and refresh Intel immediately. */
    fun selectInstrument(symbol: String, exchange: String) {
        val cleanSymbol = symbol.trim().uppercase(Locale.US)
        val cleanExchange = exchange.trim().lowercase(Locale.US).let { if (it == "bitget") "Bitget" else "" }
        if (!cleanSymbol.matches(Regex("^[A-Z0-9]{3,20}$")) || cleanExchange.isEmpty()) return
        if (preferredSymbol == cleanSymbol && preferredExchange == cleanExchange) return
        preferredSymbol = cleanSymbol
        preferredExchange = cleanExchange
        refreshNow()
    }

    @Synchronized
    fun refreshNow() {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            val attemptAt = System.currentTimeMillis()
            // Selected pairs only: the viewed instrument counts only when it is a selected perpetual; otherwise the first
            // selected perpetual is used, and with none selected nothing is read.
            val symbolToAnalyse = preferredSymbol?.takeIf { TradingUniverse.allows(TradingUniverse.canonical(it)) }
                ?: TradingUniverse.symbols.firstOrNull()
            if (symbolToAnalyse == null) {
                status = status.copy(state = "NO PAIR", message = "No perpetual pair is selected, so nothing is analysed. Select a pair in Pairs to trade.", lastAttemptAt = attemptAt)
                return@launch
            }
            status = status.copy(state = "FETCHING", message = "Refreshing live candles, order book and peer markets.", lastAttemptAt = attemptAt)
            try {
                val payload = withContext(Dispatchers.IO) {
                    val universe = PerpetualUniverseScanner.scan(forceRefresh = true)
                    val wantedSymbol: String? = symbolToAnalyse
                    val wantedExchange = preferredExchange
                    val selected = if (wantedSymbol != null && wantedExchange != null) {
                        universe.firstOrNull { it.symbol == wantedSymbol && it.broker.equals(wantedExchange, true) }
                    } else null
                    val symbol = wantedSymbol ?: selected?.symbol ?: universe.firstOrNull()?.symbol ?: symbolToAnalyse
                    val exchange = wantedExchange ?: selected?.broker ?: universe.firstOrNull()?.broker ?: "Bitget"
                    val candles = MarketRepository.klines(symbol, exchange, "5m", 300)
                        .map { MarketCandle(it.t, it.o, it.h, it.l, it.c, it.v) }
                    val book = MarketRepository.orderBook(symbol, exchange, 20)
                    val peers = linkedMapOf<String, List<MarketCandle>>()
                    universe.asSequence().filter { it.symbol != symbol && TradingUniverse.allows(it.symbol) }.distinctBy { it.symbol }.take(2).forEach { peer ->
                        val bars = MarketRepository.klines(peer.symbol, peer.broker, "5m", 120)
                            .map { MarketCandle(it.t, it.o, it.h, it.l, it.c, it.v) }
                        if (bars.isNotEmpty()) peers[peer.symbol] = bars
                    }
                    val mode = TradingModeStore.current()
                    val exposures = OrderLedger.all()
                        .filter { it.mode == mode && it.active && it.state == OrderState.CONFIRMED }
                        .map { AdvancedIntelligenceEngines.Exposure(it.symbol, it.side, it.notionalUsd) }
                    RefreshPayload(symbol, exchange, candles, book, peers, exposures)
                }
                AdvancedIntelligenceEngines.evaluate(
                    payload.symbol, payload.exchange, payload.candles, payload.book, payload.peers,
                    payload.exposures, AdvancedIntelligenceEngines.validateCandles(payload.candles)
                )
                val bookAvailable = payload.book?.let { it.bids.isNotEmpty() && it.asks.isNotEmpty() } == true
                val hasData = payload.candles.isNotEmpty() || bookAvailable
                val nextFailures = if (hasData) 0 else status.consecutiveFailures + 1
                val message = when {
                    payload.candles.size >= 60 -> "Live analysis refreshed. ${payload.candles.size} valid 5m candles; ${payload.peers.size} peer feeds."
                    payload.candles.isNotEmpty() -> "Partial market data: ${payload.candles.size} candles. More history is required for full liquidity and regime analysis."
                    payload.book != null -> "Order book received, but candle history is unavailable. Candles will be retried."
                    else -> "No usable market feed answered. Check exchange connectivity; retrying automatically."
                }
                status = IntelligenceRefreshStatus(
                    state = if (hasData) "LIVE" else "NO DATA", message = message,
                    symbol = payload.symbol, exchange = payload.exchange, candles = payload.candles.size,
                    peers = payload.peers.size, lastAttemptAt = attemptAt,
                    lastSuccessAt = if (hasData) System.currentTimeMillis() else status.lastSuccessAt,
                    consecutiveFailures = nextFailures
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = status.copy(state = "ERROR", message = "Intel refresh failed: ${e.message ?: e.javaClass.simpleName}. Automatic retry remains active.", lastAttemptAt = attemptAt, consecutiveFailures = status.consecutiveFailures + 1)
            }
        }
    }

    fun formatTimestamp(value: Long): String =
        if (value <= 0L) "Not yet" else SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(value)) + " UTC"

    private data class RefreshPayload(
        val symbol: String, val exchange: String, val candles: List<MarketCandle>,
        val book: com.scalper.bot.data.OrderBook?, val peers: Map<String, List<MarketCandle>>,
        val exposures: List<AdvancedIntelligenceEngines.Exposure>
    )
}
