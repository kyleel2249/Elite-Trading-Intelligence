package com.scalper.bot.data

import com.scalper.bot.trading.Liquidation
import com.scalper.bot.trading.TapePrint
import org.json.JSONArray
import org.json.JSONObject

data class StreamTicker(val symbol: String, val last: Double, val fundingRate: Double?, val openInterest: Double?)

sealed interface StreamEvent {
    data class Trades(val symbol: String, val prints: List<TapePrint>) : StreamEvent
    data class Book(val symbol: String, val book: OrderBook) : StreamEvent
    data class Tick(val ticker: StreamTicker) : StreamEvent
    data class Liquidations(val events: List<Liquidation>) : StreamEvent
}

/** Pure parsers for Bitget public websocket pushes (classic v2 market channels and the v3 liquidation topic). */
object StreamParsers {
    private fun number(o: JSONObject, vararg keys: String): Double? =
        keys.firstNotNullOfOrNull { o.optString(it).toDoubleOrNull()?.takeIf { v -> v.isFinite() } }

    fun parse(text: String): StreamEvent? {
        val root = try { JSONObject(text) } catch (_: Exception) { return null }
        val arg = root.optJSONObject("arg") ?: return null
        val data = root.optJSONArray("data") ?: return null
        if (arg.optString("topic") == "liquidation") return liquidations(data)
        val symbol = arg.optString("instId").takeIf { DirectMarketData.isValidSymbol(it) } ?: return null
        return when (arg.optString("channel")) {
            "trade" -> StreamEvent.Trades(symbol, trades(data))
            "books15", "books5" -> book(data)?.let { StreamEvent.Book(symbol, it) }
            "ticker" -> {
                val o = data.optJSONObject(0) ?: return null
                val last = number(o, "lastPr", "lastPrice")?.takeIf { it > 0.0 } ?: return null
                StreamEvent.Tick(StreamTicker(symbol, last, number(o, "fundingRate"), number(o, "holdingAmount", "openInterest")))
            }
            else -> null
        }
    }

    private fun trades(data: JSONArray): List<TapePrint> = (0 until data.length()).mapNotNull { i ->
        val o = data.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("tradeId")
        val price = number(o, "price")
        val size = number(o, "size")
        val at = o.optString("ts").toLongOrNull()
        val side = o.optString("side").lowercase()
        if (id.isEmpty() || price == null || size == null || at == null) null
        // A print without a taker side is kept and classified later by the quote / tick rule.
        else if (side != "buy" && side != "sell") TapePrint(id, at, price, size, false, com.scalper.bot.trading.AggressorSource.UNKNOWN)
        else TapePrint(id, at, price, size, side == "buy")
    }

    private fun levels(a: JSONArray?): List<BookEntry> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { i ->
        val row = a.optJSONArray(i) ?: return@mapNotNull null
        val price = row.optString(0).toDoubleOrNull()
        val qty = row.optString(1).toDoubleOrNull()
        if (price == null || qty == null || !(price > 0.0) || !(qty > 0.0)) null else BookEntry(price, qty)
    }

    private fun book(data: JSONArray): OrderBook? {
        val o = data.optJSONObject(0) ?: return null
        val bids = levels(o.optJSONArray("bids")).sortedByDescending { it.price }
        val asks = levels(o.optJSONArray("asks")).sortedBy { it.price }
        return if (bids.isEmpty() || asks.isEmpty()) null else OrderBook(bids, asks)
    }

    /** Bitget reports side "buy" for a liquidated long. */
    private fun liquidations(data: JSONArray): StreamEvent.Liquidations = StreamEvent.Liquidations((0 until data.length()).mapNotNull { i ->
        val o = data.optJSONObject(i) ?: return@mapNotNull null
        val symbol = o.optString("symbol")
        val side = o.optString("side").lowercase()
        val usd = number(o, "amount")
        val at = o.optString("ts").toLongOrNull()
        if (symbol.isEmpty() || usd == null || at == null || (side != "buy" && side != "sell")) null
        else Liquidation(symbol, side == "buy", usd, at)
    })
}
