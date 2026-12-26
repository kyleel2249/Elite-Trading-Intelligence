package com.scalper.bot.data

import org.json.JSONObject

data class Kline(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double)
data class Ticker(val symbol: String, val last: Double, val change24hPct: Double?, val fundingRate: Double?, val indexPrice: Double? = null)

/** Pure parsers for the backend's normalised JSON so they can be unit tested on the JVM. */
object MarketParsers {
    fun parseKlines(body: String): List<Kline> {
        val root = JSONObject(body)
        if (!root.optBoolean("ok", false)) return emptyList()
        val arr = root.optJSONArray("candles") ?: return emptyList()
        val out = ArrayList<Kline>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.optLong("t", 0L)
            val open = o.optDouble("o", Double.NaN)
            val high = o.optDouble("h", Double.NaN)
            val low = o.optDouble("l", Double.NaN)
            val close = o.optDouble("c", Double.NaN)
            val volume = o.optDouble("v", 0.0)
            if (isValidOhlc(t, open, high, low, close, volume)) out += Kline(t, open, high, low, close, volume)
        }
        return out
    }

    internal fun isValidOhlc(t: Long, open: Double, high: Double, low: Double, close: Double, volume: Double): Boolean =
        t > 0L && open.isFinite() && high.isFinite() && low.isFinite() && close.isFinite() &&
            volume.isFinite() && open > 0.0 && high > 0.0 && low > 0.0 && close > 0.0 &&
            volume >= 0.0 && high >= maxOf(open, close, low) && low <= minOf(open, close, high)

    fun parseTickers(body: String): List<Ticker> {
        val root = JSONObject(body)
        if (!root.optBoolean("ok", false)) return emptyList()
        val arr = root.optJSONArray("tickers") ?: return emptyList()
        val out = ArrayList<Ticker>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val last = o.optDouble("last", 0.0)
            if (last.isFinite() && last > 0.0) out += Ticker(
                symbol = o.getString("symbol"),
                last = last,
                change24hPct = if (o.isNull("change24hPct")) null else o.optDouble("change24hPct"),
                fundingRate = if (o.isNull("fundingRate")) null else o.optDouble("fundingRate"),
                indexPrice = o.optDouble("indexPrice").takeIf { it.isFinite() && it > 0.0 }
            )
        }
        return out
    }

    fun parseOrderResult(body: String): OrderResult {
        val o = JSONObject(body)
        return OrderResult(
            accepted = o.optBoolean("ok", false),
            mode = o.optString("mode", "unknown"),
            message = o.optString("message", o.optString("error", "")),
            exchangeOrderId = if (o.isNull("exchangeOrderId")) null else o.optString("exchangeOrderId"),
            entryPrice = if (o.isNull("entryPrice")) null else o.optDouble("entryPrice")
        )
    }
}

data class OrderResult(val accepted: Boolean, val mode: String, val message: String, val exchangeOrderId: String?, val entryPrice: Double? = null,
    /** True only when Bitget itself reported a fill. */
    val confirmed: Boolean = false)

data class BookEntry(val price: Double, val qty: Double)
data class OrderBook(val bids: List<BookEntry>, val asks: List<BookEntry>) {
    /** (bid depth - ask depth) / total depth in percent over the levels supplied; 0 when the book is empty. */
    fun imbalancePct(levels: Int = 10): Double {
        val b = bids.take(levels).sumOf { it.qty }
        val a = asks.take(levels).sumOf { it.qty }
        val t = b + a
        return if (t > 0.0) (b - a) / t * 100.0 else 0.0
    }
}

/** Parses the backend's /api/market/orderbook JSON. */
fun MarketParsers.parseOrderBook(body: String): OrderBook? {
    val root = JSONObject(body)
    if (!root.optBoolean("ok", false)) return null
    fun levels(key: String): List<BookEntry> {
        val arr = root.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val p = o.optDouble("p", Double.NaN); val q = o.optDouble("q", Double.NaN)
            if (p.isFinite() && q.isFinite() && p > 0.0) BookEntry(p, q) else null
        }
    }
    val bids = levels("bids"); val asks = levels("asks")
    return if (bids.isEmpty() && asks.isEmpty()) null else OrderBook(bids, asks)
}
