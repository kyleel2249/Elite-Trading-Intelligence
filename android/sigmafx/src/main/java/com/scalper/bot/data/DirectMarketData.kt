package com.scalper.bot.data

import org.json.JSONObject

/**
 * Public, unauthenticated Bitget v2 market endpoints, used when the backend is unconfigured or unreachable so
 * that Live screens still read live prices. No keys are sent. Parsers are pure and unit tested on fixtures.
 */
object DirectMarketData {
    private val bitgetIv = mapOf("1m" to "1m", "3m" to "3m", "5m" to "5m", "15m" to "15m", "30m" to "30m", "1h" to "1H", "4h" to "4H", "1d" to "1D")
    private val symbolRe = Regex("^[A-Z0-9]{3,20}$")

    fun isValidSymbol(s: String) = symbolRe.matches(s)

    fun klinesUrl(exchange: String, symbol: String, interval: String, limit: Int): String? {
        if (!isValidSymbol(symbol)) return null
        val n = limit.coerceIn(1, 1000)
        return when (exchange) {
            "bitget" -> bitgetIv[interval]?.let { "https://api.bitget.com/api/v2/mix/market/candles?symbol=$symbol&productType=USDT-FUTURES&granularity=$it&limit=$n" }
            else -> null
        }
    }

    /** Candles that opened before [endTime], 200 per request: how history older than the 1000 recent candles is read. */
    fun historyUrl(exchange: String, symbol: String, interval: String, endTime: Long): String? {
        if (exchange != "bitget" || !isValidSymbol(symbol) || endTime <= 0L) return null
        return bitgetIv[interval]?.let { "https://api.bitget.com/api/v2/mix/market/history-candles?symbol=$symbol&productType=USDT-FUTURES&granularity=$it&endTime=$endTime&limit=200" }
    }

    /** Public exchange contract catalogues. Only active USDT-settled perpetual contracts are returned. */
    fun instrumentsUrl(exchange: String): String? = when (exchange) {
        "bitget" -> "https://api.bitget.com/api/v2/mix/market/contracts?productType=USDT-FUTURES"
        else -> null
    }

    fun parseInstruments(exchange: String, body: String): List<String> {
        val root = JSONObject(body)
        val symbols = linkedSetOf<String>()
        when (exchange) {
            "bitget" -> {
                if (root.optString("code") != "00000") return emptyList()
                val rows = root.optJSONArray("data") ?: return emptyList()
                for (i in 0 until rows.length()) {
                    val item = rows.optJSONObject(i) ?: continue
                    val symbol = item.optString("symbol")
                    if (item.optString("symbolStatus") == "normal" &&
                        item.optString("quoteCoin") == "USDT" && symbol == "GBPUSDUSDT" &&
                        isValidSymbol(symbol)) symbols += symbol
                }
            }
        }
        return symbols.sorted()
    }

    fun tickersUrl(exchange: String): String? = when (exchange) {
        "bitget" -> "https://api.bitget.com/api/v2/mix/market/tickers?productType=USDT-FUTURES"
        else -> null
    }

    fun orderBookUrl(exchange: String, symbol: String, limit: Int): String? {
        if (!isValidSymbol(symbol)) return null
        val n = limit.coerceIn(1, 50)
        return when (exchange) {
            "bitget" -> "https://api.bitget.com/api/v2/mix/market/merge-depth?symbol=$symbol&productType=USDT-FUTURES&limit=$n"
            else -> null
        }
    }

    /** Public recent trades (the tape). Only Bitget is read, the one exchange the bots trade. */
    fun tradesUrl(exchange: String, symbol: String, limit: Int = 100): String? =
        if (exchange == "bitget" && isValidSymbol(symbol)) "https://api.bitget.com/api/v2/mix/market/fills?symbol=$symbol&productType=USDT-FUTURES&limit=${limit.coerceIn(1, 100)}"
        else null

    fun parseTrades(exchange: String, body: String): List<com.scalper.bot.trading.TapePrint> {
        val root = JSONObject(body)
        if (exchange != "bitget" || root.optString("code") != "00000") return emptyList()
        val rows = root.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<com.scalper.bot.trading.TapePrint>(rows.length())
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val id = o.optString("tradeId")
            val price = d(o.opt("price"))
            val size = d(o.opt("size"))
            val at = o.optString("ts").toLongOrNull()
            val side = o.optString("side").lowercase()
            if (id.isEmpty() || price == null || size == null || at == null) continue
            // A print without a taker side is kept and classified later by the quote / tick rule.
            out += if (side != "buy" && side != "sell") com.scalper.bot.trading.TapePrint(id, at, price, size, false, com.scalper.bot.trading.AggressorSource.UNKNOWN)
            else com.scalper.bot.trading.TapePrint(id, at, price, size, side == "buy")
        }
        return out
    }

    private fun d(v: Any?): Double? = v?.toString()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    fun parseKlines(exchange: String, body: String): List<Kline> {
        val root = JSONObject(body)
        val rows = when (exchange) {
            "bitget" -> if (root.optString("code") == "00000") root.optJSONArray("data") else null
            else -> null
        } ?: return emptyList()
        val out = ArrayList<Kline>(rows.length())
        for (i in 0 until rows.length()) {
            val r = rows.optJSONArray(i) ?: continue
            val t = d(r.opt(0)); val o = d(r.opt(1)); val h = d(r.opt(2)); val l = d(r.opt(3)); val c = d(r.opt(4)); val v = d(r.opt(5))
            if (t != null && o != null && h != null && l != null && c != null && v != null &&
                MarketParsers.isValidOhlc(t.toLong(), o, h, l, c, v)) out += Kline(t.toLong(), o, h, l, c, v)
        }
        return out.sortedBy { it.t }
    }

    fun parseTickers(exchange: String, body: String): List<Ticker> {
        val root = JSONObject(body)
        val rows = when (exchange) {
            "bitget" -> if (root.optString("code") == "00000") root.optJSONArray("data") else null
            else -> null
        } ?: return emptyList()
        val out = ArrayList<Ticker>(rows.length())
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val symbol = o.optString("symbol")
            if (symbol.isEmpty()) continue
            val last = d(o.opt("lastPr")) ?: continue
            val chg = d(o.opt("change24h"))?.times(100.0)
            if (last > 0.0) out += Ticker(symbol, last, chg, d(o.opt("fundingRate")), d(o.opt("indexPrice"))?.takeIf { it > 0.0 })
        }
        return out
    }

    fun parseOrderBook(exchange: String, body: String): OrderBook? {
        val root = JSONObject(body)
        var bidsArr: org.json.JSONArray? = null
        var asksArr: org.json.JSONArray? = null
        if (exchange == "bitget" && root.optString("code") == "00000") {
            val data = root.optJSONObject("data")
            bidsArr = data?.optJSONArray("bids"); asksArr = data?.optJSONArray("asks")
        }
        fun levels(arr: org.json.JSONArray?): List<BookEntry> {
            if (arr == null) return emptyList()
            val out = ArrayList<BookEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val r = arr.optJSONArray(i) ?: continue
                val p = d(r.opt(0)); val q = d(r.opt(1))
                if (p != null && q != null && p > 0.0) out += BookEntry(p, q)
            }
            return out
        }
        val bids = levels(bidsArr); val asks = levels(asksArr)
        return if (bids.isEmpty() && asks.isEmpty()) null else OrderBook(bids, asks)
    }
}
