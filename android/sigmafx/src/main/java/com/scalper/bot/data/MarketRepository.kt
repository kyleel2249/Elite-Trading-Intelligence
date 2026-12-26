package com.scalper.bot.data

import com.scalper.bot.trading.BackendHealthMonitor
import com.scalper.bot.trading.BackendState
import com.scalper.bot.trading.TradingUniverse
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Read-only market data. The backend (Cloudflare Pages market endpoints under /api/market/) is tried first; if it is not configured, offline,
 * unreachable or returns something unusable, the same public Bitget endpoints are read directly. Either way Live both see
 * live market data; nothing here is simulated. Returns null/empty only when no source answered.
 *
 * While [BackendHealthMonitor] says the backend is OFFLINE the backend attempt is skipped entirely, so a dead backend does not add
 * its connect timeout to every market call. The monitor keeps probing and traffic returns to the backend as soon as it reconnects.
 */
object MarketRepository {
    private fun exchangeParam(broker: String): String? = when (broker.lowercase()) {
        "bitget" -> "bitget"
        else -> null
    }

    /** USD quoted in USDT is a stablecoin peg, not a currency pair. */
    private fun listedForex(symbol: String): Boolean = symbol != "USDUSDT" && ForexMarketUniverse.isBitgetForexPerpetual(symbol)

    /** Configured and not known to be down. UNKNOWN (cold start) and DEGRADED still try the backend. */
    private fun backendWorthTrying(): Boolean =
        BackendConfig.isConfigured && BackendHealthMonitor.health.value.state != BackendState.OFFLINE

    private suspend fun <T> backendThenDirect(
        backendPath: String,
        directUrl: String?,
        parseBackend: (String) -> T?,
        parseDirect: (String) -> T?
    ): T? {
        if (backendWorthTrying()) {
            try {
                val r = ApiClient.get(backendPath)
                if (r.code == 200) parseBackend(r.body)?.let { return it }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                BackendHealthMonitor.kick() // a network error is a reason to re-check health now, not on the next timer
            }
        }
        if (directUrl == null) return null
        return try {
            val r = ApiClient.getUrl(directUrl)
            if (r.code == 200) parseDirect(r.body) else null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }


    /**
     * The active forex USDT perpetuals, backend-first with public exchange fallback. Sigmael Auto Trade lists forex pairs only:
     * crypto, metals and other non-forex contracts are filtered out of both sources.
     */
    suspend fun instruments(broker: String): List<String> {
        val ex = exchangeParam(broker) ?: return emptyList()
        val backend = if (backendWorthTrying()) try {
            val r = ApiClient.get("/api/market/instruments?exchange=$ex")
            if (r.code == 200) {
                val root = JSONObject(r.body)
                if (root.optBoolean("ok")) {
                    val rows = root.optJSONArray("symbols")
                    if (rows != null) (0 until rows.length()).mapNotNull { rows.optString(it).takeIf(DirectMarketData::isValidSymbol) }.distinct().sorted()
                    else emptyList()
                } else emptyList()
            } else emptyList()
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            BackendHealthMonitor.kick()
            emptyList()
        } else emptyList()
        val forexBackend = backend.filter(::listedForex)
        if (forexBackend.isNotEmpty()) return forexBackend
        val url = DirectMarketData.instrumentsUrl(ex) ?: return emptyList()
        return try {
            val r = ApiClient.getUrl(url)
            if (r.code == 200) DirectMarketData.parseInstruments(ex, r.body).filter(::listedForex) else emptyList()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }


    @Volatile private var perpetualsAt = 0L
    @Volatile private var perpetualsCache: List<String> = emptyList()

    /** The Bitget forex perpetual list, re-read at most every five minutes; a failed read keeps the last good list. */
    private suspend fun listedPerpetuals(): List<String> {
        val now = System.currentTimeMillis()
        if (perpetualsCache.isNotEmpty() && now - perpetualsAt < 5 * 60_000L) return perpetualsCache
        val fresh = instruments("bitget")
        if (fresh.isNotEmpty()) { perpetualsCache = fresh; perpetualsAt = now }
        return fresh.ifEmpty { perpetualsCache }
    }

    /** The only strategy candle source: GBPUSDUSDT Bitget USDT perpetuals. No spot or CFD fallback exists. */
    suspend fun forexKlines(pair: String, interval: String, limit: Int = 400): List<Kline> {
        val symbol = pair.trim().uppercase()
        if (symbol != TradingUniverse.ONLY_SYMBOL || interval !in setOf("5m", "1h")) return emptyList()
        if (symbol !in listedPerpetuals()) return emptyList()
        return klines(symbol, "bitget", interval, limit)
    }

    suspend fun tickers(broker: String): List<Ticker> {
        val ex = exchangeParam(broker) ?: return emptyList()
        return backendThenDirect(
            "/api/market/tickers?exchange=$ex", DirectMarketData.tickersUrl(ex),
            { MarketParsers.parseTickers(it).takeIf { l -> l.isNotEmpty() } },
            { DirectMarketData.parseTickers(ex, it).takeIf { l -> l.isNotEmpty() } }
        ) ?: emptyList()
    }

    suspend fun ticker(symbol: String, broker: String): Ticker? {
        val ex = exchangeParam(broker) ?: return null
        if (!DirectMarketData.isValidSymbol(symbol)) return null
        return backendThenDirect(
            "/api/market/tickers?exchange=$ex&symbol=$symbol", DirectMarketData.tickersUrl(ex),
            { MarketParsers.parseTickers(it).firstOrNull { t -> t.symbol == symbol } },
            { DirectMarketData.parseTickers(ex, it).firstOrNull { t -> t.symbol == symbol } }
        )
    }

    suspend fun lastPrice(symbol: String, broker: String): Double? = ticker(symbol, broker)?.last

    suspend fun klines(symbol: String, broker: String, interval: String, limit: Int = 200): List<Kline> {
        val ex = exchangeParam(broker) ?: return emptyList()
        if (!DirectMarketData.isValidSymbol(symbol)) return emptyList()
        return backendThenDirect(
            "/api/market/klines?exchange=$ex&symbol=$symbol&interval=$interval&limit=$limit",
            DirectMarketData.klinesUrl(ex, symbol, interval, limit),
            { MarketParsers.parseKlines(it).takeIf { l -> l.isNotEmpty() } },
            { DirectMarketData.parseKlines(ex, it).takeIf { l -> l.isNotEmpty() } }
        ) ?: emptyList()
    }

    /** One page of older candles. The exchange is asked first so a long download does not use the backend's rate limit. */
    suspend fun klinesBefore(symbol: String, broker: String, interval: String, endTime: Long): List<Kline> {
        val ex = exchangeParam(broker) ?: return emptyList()
        val url = DirectMarketData.historyUrl(ex, symbol, interval, endTime) ?: return emptyList()
        val direct = try {
            val r = ApiClient.getUrl(url)
            if (r.code == 200) DirectMarketData.parseKlines(ex, r.body) else emptyList()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        if (direct.isNotEmpty() || !backendWorthTrying()) return direct
        return try {
            val r = ApiClient.get("/api/market/klines?exchange=$ex&symbol=$symbol&interval=$interval&limit=200&endTime=$endTime")
            if (r.code == 200) MarketParsers.parseKlines(r.body) else emptyList()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }

    private suspend fun backendKlines(path: String): List<Kline> {
        if (!backendWorthTrying()) return emptyList()
        return try {
            val response = ApiClient.get(path)
            if (response.code == 200) MarketParsers.parseKlines(response.body) else emptyList()
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            BackendHealthMonitor.kick()
            emptyList()
        }
    }

    /** Recent public trades, read directly from the exchange. Empty when unavailable; callers then fall back to candle proxies. */
    suspend fun recentTrades(symbol: String, broker: String): List<com.scalper.bot.trading.TapePrint> {
        val ex = exchangeParam(broker) ?: return emptyList()
        val url = DirectMarketData.tradesUrl(ex, symbol) ?: return emptyList()
        return try {
            val r = ApiClient.getUrl(url)
            if (r.code == 200) DirectMarketData.parseTrades(ex, r.body) else emptyList()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }

    suspend fun orderBook(symbol: String, broker: String, limit: Int = 10): OrderBook? {
        val ex = exchangeParam(broker) ?: return null
        if (!DirectMarketData.isValidSymbol(symbol)) return null
        return backendThenDirect(
            "/api/market/orderbook?exchange=$ex&symbol=$symbol&limit=$limit",
            DirectMarketData.orderBookUrl(ex, symbol, limit),
            { MarketParsers.parseOrderBook(it) },
            { DirectMarketData.parseOrderBook(ex, it) }
        )
    }
}
