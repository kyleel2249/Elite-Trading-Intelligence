package com.sigmael.bot.domain.intel

import com.sigmael.bot.domain.BitgetTransport
import com.sigmael.bot.domain.HttpsTransport
import com.sigmael.bot.domain.MarketBar
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Public, read-only Bitget market data for the Intel page. No credentials are sent. */
class IntelFeed(
    private val transport: BitgetTransport = HttpsTransport,
    private val now: () -> Long = System::currentTimeMillis
) {
    private fun data(path: String): Any? {
        val reply = transport.send("GET", "https://api.bitget.com/api/v2/mix/market/$path", mapOf("Accept" to "application/json"), null)
        val root = runCatching { JSONObject(reply.body) }.getOrNull() ?: throw IOException("Bitget market feed unreadable (HTTP ${reply.code}).")
        if (reply.code !in 200..299 || root.optString("code") != "00000") throw IOException("Bitget market feed: " + root.optString("msg", "HTTP ${reply.code}").take(120))
        return root.opt("data")
    }

    /** Closed candles only, oldest first: the forming candle is dropped. */
    fun candles(symbol: String, granularity: String, limit: Int): List<MarketBar> {
        val length = when (granularity) {
            "5m" -> 300_000L
            "15m" -> 900_000L
            "1H" -> 3_600_000L
            "4H" -> 14_400_000L
            else -> throw IllegalArgumentException("Unsupported granularity $granularity")
        }
        val rows = data("candles?productType=usdt-futures&symbol=$symbol&granularity=$granularity&limit=$limit") as? JSONArray ?: return emptyList()
        val time = now()
        return (0 until rows.length()).mapNotNull { i ->
            val r = rows.optJSONArray(i) ?: return@mapNotNull null
            fun n(k: Int) = r.optString(k).toDoubleOrNull() ?: Double.NaN
            val opened = r.optString(0).toLongOrNull() ?: return@mapNotNull null
            MarketBar(opened, n(1), n(2), n(3), n(4), n(5)).takeIf { it.isValid() && opened + length <= time }
        }.sortedBy { it.openedAtMillis }.distinctBy { it.openedAtMillis }
    }

    fun orderBook(symbol: String): OrderBook? {
        val book = data("merge-depth?productType=usdt-futures&symbol=$symbol&limit=15") as? JSONObject ?: return null
        fun side(key: String): List<BookLevel> {
            val rows = book.optJSONArray(key) ?: return emptyList()
            return (0 until rows.length()).mapNotNull { i ->
                val level = rows.optJSONArray(i) ?: return@mapNotNull null
                val price = level.optString(0).toDoubleOrNull() ?: return@mapNotNull null
                val size = level.optString(1).toDoubleOrNull() ?: return@mapNotNull null
                if (price > 0 && size > 0) BookLevel(price, size) else null
            }
        }
        return OrderBook(side("bids").sortedByDescending { it.price }, side("asks").sortedBy { it.price })
    }

    /** One full Intel pass. A failed peer, book or higher timeframe degrades the report instead of ending it. */
    fun analyse(symbol: String, peers: List<String>, exposures: List<Exposure>?): IntelligenceSnapshot {
        val candles = candles(symbol, "5m", 300)
        if (candles.isEmpty()) throw IOException("No closed candles for $symbol.")
        val book = runCatching { orderBook(symbol) }.getOrNull()
        val peerBars = peers.associateWith { runCatching { candles(it, "5m", 120) }.getOrDefault(emptyList()) }.filterValues { it.isNotEmpty() }
        val frames = listOf("4H", "1H", "15m").map { runCatching { candles(symbol, it, 200) }.getOrDefault(emptyList()) }
        return IntelligenceEngines.evaluate(symbol, candles, book, peerBars, exposures, frames, now())
    }
}
