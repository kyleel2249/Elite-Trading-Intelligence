package com.scalper.bot.data

import com.scalper.bot.trading.LiquidationWindow
import com.scalper.bot.trading.OpenInterestTrack
import com.scalper.bot.trading.OrderFlowHub
import com.scalper.bot.trading.TapePrint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Live public market feed: trades, 15-level book, ticker (funding, open interest) and liquidations. It reconnects on
 * its own. Every reader treats missing or old data as absent, so callers fall back to REST polling.
 */
object BitgetStream {
    private const val MARKET_URL = "wss://ws.bitget.com/v2/ws/public"
    private const val LIQUIDATION_URL = "wss://ws.bitget.com/v3/ws/public"
    private const val PING_MS = 25_000L
    private const val SILENT_MS = 70_000L
    private const val MAX_PRINTS = 600

    private class Timed<T>(val value: T, val atMs: Long)

    private val client by lazy { OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val prints = HashMap<String, ArrayDeque<TapePrint>>()
    private val books = HashMap<String, Timed<OrderBook>>()
    private val tickers = HashMap<String, Timed<StreamTicker>>()
    val liquidations = LiquidationWindow()
    val openInterest = OpenInterestTrack()

    private var symbols: Set<String> = emptySet()
    private var jobs: List<Job> = emptyList()
    @Volatile private var lastMarketMs = 0L
    @Volatile private var lastLiquidationLinkMs = 0L

    /** Starts or re-subscribes for [wanted]. Calling again with the same set does nothing. */
    fun ensure(wanted: Set<String>) = synchronized(lock) {
        val valid = wanted.filter { DirectMarketData.isValidSymbol(it) }.toSet()
        if (valid == symbols && jobs.all { it.isActive } && jobs.isNotEmpty()) return@synchronized
        stopLocked()
        if (valid.isEmpty()) return@synchronized
        symbols = valid
        val market = JSONArray()
        valid.forEach { s ->
            listOf("trade", "books15", "ticker").forEach { c -> market.put(JSONObject().put("instType", "USDT-FUTURES").put("channel", c).put("instId", s)) }
        }
        // Subscribe frames must stay under 4096 bytes.
        val frames = (0 until market.length()).map { market.getJSONObject(it) }.chunked(30)
            .map { chunk -> JSONObject().put("op", "subscribe").put("args", JSONArray(chunk)).toString() }
        val liq = JSONObject().put("op", "subscribe")
            .put("args", JSONArray().put(JSONObject().put("instType", "usdt-futures").put("topic", "liquidation"))).toString()
        jobs = listOf(
            scope.launch { maintain(MARKET_URL, frames) { lastMarketMs = it } },
            scope.launch { maintain(LIQUIDATION_URL, listOf(liq)) { lastLiquidationLinkMs = it } }
        )
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        symbols = emptySet()
    }

    private suspend fun maintain(url: String, frames: List<String>, heard: (Long) -> Unit) {
        var backoff = 1_000L
        while (scope.isActive) {
            var open = true
            var lastHeard = System.currentTimeMillis()
            val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { frames.forEach { webSocket.send(it) } }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    lastHeard = System.currentTimeMillis()
                    heard(lastHeard)
                    if (text != "pong") accept(text)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { open = false }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { open = false }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { open = false }
            })
            try {
                while (open && System.currentTimeMillis() - lastHeard < SILENT_MS) {
                    delay(PING_MS)
                    socket.send("ping")
                }
            } finally {
                socket.cancel()
            }
            backoff = if (System.currentTimeMillis() - lastHeard < SILENT_MS) 1_000L else (backoff * 2).coerceAtMost(60_000L)
            delay(backoff)
        }
    }

    internal fun accept(text: String, nowMs: Long = System.currentTimeMillis()) {
        when (val e = StreamParsers.parse(text) ?: return) {
            is StreamEvent.Trades -> {
                synchronized(lock) {
                    val q = prints.getOrPut(e.symbol) { ArrayDeque() }
                    e.prints.forEach { q.addLast(it) }
                    while (q.size > MAX_PRINTS) q.removeFirst()
                }
                // Every print reaches the order-flow engine as it arrives, not only the last few hundred at decision time.
                OrderFlowHub.onStreamTrades(e.symbol, e.prints, nowMs)
            }
            is StreamEvent.Book -> {
                synchronized(lock) { books[e.symbol] = Timed(e.book, nowMs) }
                OrderFlowHub.onStreamBook(e.symbol, e.book, nowMs)
            }
            is StreamEvent.Tick -> {
                synchronized(lock) { tickers[e.ticker.symbol] = Timed(e.ticker, nowMs) }
                val oi = e.ticker.openInterest
                if (oi != null) openInterest.add(e.ticker.symbol, nowMs, oi, e.ticker.last)
            }
            is StreamEvent.Liquidations -> e.events.forEach { liquidations.add(it, nowMs) }
        }
    }

    fun trades(symbol: String, nowMs: Long = System.currentTimeMillis()): List<TapePrint> = synchronized(lock) {
        val q = prints[symbol] ?: return@synchronized emptyList()
        if (q.isEmpty() || nowMs - q.last().atMs > 20_000L) emptyList() else q.toList()
    }

    fun book(symbol: String, nowMs: Long = System.currentTimeMillis()): OrderBook? = synchronized(lock) {
        books[symbol]?.takeIf { nowMs - it.atMs <= 5_000L }?.value
    }

    fun ticker(symbol: String, nowMs: Long = System.currentTimeMillis()): StreamTicker? = synchronized(lock) {
        tickers[symbol]?.takeIf { nowMs - it.atMs <= 15_000L }?.value
    }

    fun status(nowMs: Long = System.currentTimeMillis()): String = when {
        synchronized(lock) { jobs.isEmpty() } -> "Live feed idle (starts with department trading)"
        nowMs - lastMarketMs > SILENT_MS -> "Live feed connecting; using polled data"
        else -> "Live feed connected" + if (nowMs - lastLiquidationLinkMs > SILENT_MS) " (liquidations unavailable)" else " with liquidations"
    }
}
