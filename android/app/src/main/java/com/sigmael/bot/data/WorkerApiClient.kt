package com.sigmael.bot.data

import com.sigmael.bot.BuildConfig
import com.sigmael.bot.domain.TradeRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.IOException
import kotlin.math.abs

data class ApiConnectivity(
    val connected: Boolean,
    val detail: String,
    val checkedAtMillis: Long = System.currentTimeMillis()
)

data class NativeMarketTicker(
    val symbol: String,
    val provider: String,
    val lastPrice: Double,
    val priceChangePercent: Double,
    val highPrice: Double,
    val lowPrice: Double,
    val volume: Double,
    val timestamp: Long = System.currentTimeMillis()
)

data class NativeCandle(
    val openedAt: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
)

data class NativeAgent(
    val id: String,
    val name: String,
    val mandate: String,
    val responsibilities: List<String> = emptyList()
)

data class NativeProvider(
    val id: String,
    val lastStatus: Int?,
    val lastError: String?,
    val lastSuccessAt: String?
)

data class NativeCouncilSummary(
    val action: String,
    val confidence: Double,
    val rationale: List<String>,
    val vetoedBy: String?,
    val reports: List<String>,
    val generatedAt: String?
)

data class NativeAgentMemory(
    val durable: Boolean,
    val total: Int,
    val buy: Int,
    val sell: Int,
    val noTrade: Int,
    val executedPaper: Int,
    val averageConfidence: Double,
    val latestAtMillis: Long?,
    val symbol: String?
)

data class NativeDashboard(
    val ticker: NativeMarketTicker?,
    val candles: List<NativeCandle>,
    val agents: List<NativeAgent>,
    val providers: List<NativeProvider>,
    val warnings: List<String>,
    val timeframeCandles: Map<String, List<NativeCandle>> = emptyMap(),
    val receivedAtMillis: Long = System.currentTimeMillis(),
    val council: NativeCouncilSummary? = null,
    val agentMemory: NativeAgentMemory? = null,
    val portfolioTickers: List<NativeMarketTicker> = emptyList()
)

/**
 * Typed native client for public/read-only Worker endpoints.
 *
 * No execution token, broker key, order submission, or credential persistence
 * is implemented here. Order entry and agent control live in [TradeApiClient].
 */
class WorkerApiClient(
    private val baseUrl: String = BuildConfig.WEB_APP_URL
) {
    /** Public, read-only device-side fallback when Cloudflare's Worker egress is blocked by Bitget. */
    private fun directBitgetData(path: String): JSONArray {
        val connection = URL("https://api.bitget.com/api/v2/mix/market/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val root = runCatching { JSONObject(stream?.bufferedReader()?.use { it.readText().take(4_000_000) }.orEmpty()) }.getOrNull()
                ?: throw IOException("Bitget returned an unreadable market response.")
            if (code !in 200..299 || root.optString("code") != "00000") throw IOException("Bitget market feed returned HTTP $code.")
            return root.optJSONArray("data") ?: JSONArray()
        } finally {
            connection.disconnect()
        }
    }

    private fun directBitgetTicker(symbol: String): NativeMarketTicker? {
        val row = directBitgetData("ticker?productType=usdt-futures&symbol=$symbol").optJSONObject(0) ?: return null
        val last = row.optString("lastPr").toDoubleOrNull() ?: row.optDouble("lastPr", Double.NaN)
        if (!last.isFinite() || last <= 0.0) return null
        val change = row.optString("change24h").toDoubleOrNull() ?: row.optDouble("change24h", 0.0)
        return NativeMarketTicker(
            symbol = row.optString("symbol", symbol),
            provider = "bitget_direct_mobile",
            lastPrice = last,
            priceChangePercent = if (abs(change) <= 1.0) change * 100.0 else change,
            highPrice = row.optString("high24h").toDoubleOrNull() ?: last,
            lowPrice = row.optString("low24h").toDoubleOrNull() ?: last,
            volume = row.optString("baseVolume").toDoubleOrNull() ?: 0.0,
            timestamp = row.optString("ts").toLongOrNull() ?: System.currentTimeMillis()
        )
    }

    private fun parseCandleRows(rows: JSONArray): List<NativeCandle> = buildList {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: continue
            if (row.length() < 6) continue
            val candle = NativeCandle(
                row.optLong(0), row.optDouble(1, Double.NaN), row.optDouble(2, Double.NaN),
                row.optDouble(3, Double.NaN), row.optDouble(4, Double.NaN), row.optDouble(5, Double.NaN)
            )
            if (listOf(candle.open, candle.high, candle.low, candle.close, candle.volume).all { it.isFinite() } &&
                candle.open > 0 && candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                candle.low <= minOf(candle.open, candle.close, candle.high) && candle.volume >= 0
            ) add(candle)
        }
    }.sortedBy { it.openedAt }.distinctBy { it.openedAt }

    private fun directBitgetCandles(symbol: String, interval: String, limit: Int): List<NativeCandle> {
        val granularity = when (interval.lowercase()) {
            "1h" -> "1H"
            "4h" -> "4H"
            "1d" -> "1D"
            else -> interval
        }
        return parseCandleRows(directBitgetData("candles?productType=usdt-futures&symbol=$symbol&granularity=$granularity&limit=$limit"))
    }

    suspend fun checkProviders(): ApiConnectivity = withContext(Dispatchers.IO) {
        val response = request("/api/market/providers")
        if (response.code in 200..299) {
            ApiConnectivity(true, "Worker API responding · exchange registry available")
        } else {
            ApiConnectivity(false, "Worker API returned HTTP ${response.code}")
        }
    }

    suspend fun loadDashboard(symbol: String = "XAUUSDT"): NativeDashboard = withContext(Dispatchers.IO) {
        require(TradeRules.isAllowedPortfolioSymbol(symbol)) { "Only Gold, GBP and EUR portfolios are enabled." }
        val warnings = mutableListOf<String>()

        val tickerResponse = request("/api/market/ticker?venue=bitget&market=futures&category=USDT-FUTURES&symbol=" + enc(symbol))
        val workerTicker = if (tickerResponse.code in 200..299) runCatching {
            val j = JSONObject(tickerResponse.body)
            NativeMarketTicker(
                symbol = j.optString("symbol", symbol),
                provider = tickerResponse.provider ?: "worker",
                lastPrice = j.optDouble("lastPrice", Double.NaN),
                priceChangePercent = j.optDouble("priceChangePercent", Double.NaN),
                highPrice = j.optDouble("highPrice", Double.NaN),
                lowPrice = j.optDouble("lowPrice", Double.NaN),
                volume = j.optDouble("volume", Double.NaN)
            ).takeIf { it.lastPrice.isFinite() && it.lastPrice > 0.0 }
        }.getOrNull() else null
        val ticker = workerTicker ?: runCatching { directBitgetTicker(symbol) }.getOrNull().also {
            if (it != null) warnings += "$symbol quote sourced directly from Bitget on this device; Worker market egress is unavailable."
            else warnings += "Ticker unavailable from both Worker and direct Bitget mobile feed (HTTP ${tickerResponse.code})."
        }

        // Keep all three portfolio quotes visible while the selected portfolio drives candles and council analysis.
        val additionalTickers = coroutineScope {
            listOf("XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT").filter { it != symbol }.map { portfolioSymbol ->
                async {
                    val response = request("/api/market/ticker?venue=bitget&market=futures&category=USDT-FUTURES&symbol=" + enc(portfolioSymbol))
                    val workerQuote = if (response.code in 200..299) runCatching {
                        val j = JSONObject(response.body)
                        NativeMarketTicker(
                            symbol = j.optString("symbol", portfolioSymbol),
                            provider = response.provider ?: "worker",
                            lastPrice = j.optDouble("lastPrice", Double.NaN),
                            priceChangePercent = j.optDouble("priceChangePercent", Double.NaN),
                            highPrice = j.optDouble("highPrice", Double.NaN),
                            lowPrice = j.optDouble("lowPrice", Double.NaN),
                            volume = j.optDouble("volume", Double.NaN)
                        ).takeIf { it.lastPrice.isFinite() && it.lastPrice > 0.0 }
                    }.getOrNull() else null
                    val quote = workerQuote ?: runCatching { directBitgetTicker(portfolioSymbol) }.getOrNull()
                    Triple(portfolioSymbol, quote, workerQuote == null && quote != null)
                }
            }.awaitAll()
        }
        val portfolioTickers = buildList {
            ticker?.let { add(it) }
            additionalTickers.forEach { (portfolioSymbol, quote, directFallback) ->
                if (quote != null) {
                    add(quote)
                    if (directFallback) warnings += "$portfolioSymbol quote sourced directly from Bitget on this device."
                } else warnings += "$portfolioSymbol quote unavailable from Worker and direct Bitget mobile feed."
            }
        }.distinctBy { it.symbol }.sortedBy { quote ->
            val index = listOf("XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT").indexOf(quote.symbol)
            if (index < 0) Int.MAX_VALUE else index
        }

        fun loadCandles(interval: String, limit: Int): List<NativeCandle> {
            val response = request("/api/market/klines?venue=bitget&market=futures&category=USDT-FUTURES&symbol=" + enc(symbol) + "&interval=" + interval + "&limit=" + limit)
            val workerCandles = if (response.code in 200..299) runCatching {
                parseCandleRows(JSONArray(response.body))
            }.getOrDefault(emptyList()) else emptyList()
            if (workerCandles.isNotEmpty()) return workerCandles
            val directCandles = runCatching { directBitgetCandles(symbol, interval, limit) }.getOrDefault(emptyList())
            if (directCandles.isNotEmpty()) {
                warnings += "$interval candles sourced directly from Bitget on this device."
                return directCandles
            }
            warnings += "$interval candles unavailable from Worker and direct Bitget mobile feed (HTTP ${response.code})."
            return emptyList()
        }
        val candles = loadCandles("15m", 240)
        val timeframeCandles = mapOf(
            "4h" to loadCandles("4h", 60),
            "1h" to loadCandles("1h", 60),
            "5m" to loadCandles("5m", 60)
        )

        val agentsResponse = request("/api/agents")
        val agents = if (agentsResponse.code in 200..299) {
            runCatching {
                val rows = JSONObject(agentsResponse.body).optJSONArray("agents") ?: JSONArray()
                buildList {
                    for (i in 0 until rows.length()) {
                        val item = rows.optJSONObject(i) ?: continue
                        val responsibilities = item.optJSONArray("responsibilities")
                            ?.let { array -> (0 until array.length()).map { index -> array.optString(index) }.filter { it.isNotBlank() } }
                            .orEmpty()
                        add(NativeAgent(item.optString("id"), item.optString("name"), item.optString("mandate"), responsibilities))
                    }
                }
            }.getOrElse { warnings += "Agent roster could not be parsed."; emptyList() }
        } else {
            warnings += "Agent roster unavailable (HTTP ${agentsResponse.code})."
            emptyList()
        }

        val councilResponse = request("/api/agents/analyze?symbol=" + enc(symbol) + "&interval=15m")
        val council = if (councilResponse.code in 200..299) {
            runCatching {
                val root = JSONObject(councilResponse.body)
                val decision = root.optJSONObject("decision") ?: JSONObject()
                val rationaleJson = decision.optJSONArray("rationale") ?: JSONArray()
                val rationale = buildList {
                    for (i in 0 until rationaleJson.length()) {
                        val item = rationaleJson.opt(i)
                        if (item is String && item.isNotBlank()) add(item.take(240))
                        else if (item is JSONObject) add(item.optString("reason", item.optString("detail")).take(240))
                    }
                }.take(8)
                val reportsJson = root.optJSONArray("reports") ?: JSONArray()
                val reports = buildList {
                    for (i in 0 until reportsJson.length()) {
                        val item = reportsJson.optJSONObject(i) ?: continue
                        val name = item.optString("agent")
                        val status = item.optString("status")
                        val stance = item.optString("stance")
                        val summary = item.optString("summary")
                        if (name.isNotBlank()) add("$name · $status · $stance" + if (summary.isNotBlank()) " — ${summary.take(180)}" else "")
                    }
                }.take(12)
                NativeCouncilSummary(
                    action = decision.optString("action", "NO_TRADE").take(24),
                    confidence = decision.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
                    rationale = rationale,
                    vetoedBy = decision.optString("vetoedBy").takeIf { it.isNotBlank() && it != "null" },
                    reports = reports,
                    generatedAt = root.optString("generatedAt").takeIf { it.isNotBlank() && it != "null" }
                )
            }.getOrElse { warnings += "Agent council response could not be parsed."; null }
        } else {
            warnings += "Agent council analysis unavailable (HTTP ${councilResponse.code})."
            null
        }

        val memoryResponse = request("/api/agents/insights?symbol=" + enc(symbol))
        val agentMemory = if (memoryResponse.code in 200..299) {
            runCatching {
                val root = JSONObject(memoryResponse.body)
                val summary = root.optJSONObject("summary") ?: JSONObject()
                NativeAgentMemory(
                    durable = root.optBoolean("durable", false),
                    total = summary.optInt("total", 0).coerceAtLeast(0),
                    buy = summary.optInt("buy", 0).coerceAtLeast(0),
                    sell = summary.optInt("sell", 0).coerceAtLeast(0),
                    noTrade = summary.optInt("noTrade", 0).coerceAtLeast(0),
                    executedPaper = summary.optInt("executedPaper", 0).coerceAtLeast(0),
                    averageConfidence = summary.optDouble("averageConfidence", 0.0).coerceIn(0.0, 1.0),
                    latestAtMillis = if (summary.isNull("latestAt")) null else summary.optLong("latestAt"),
                    symbol = summary.optString("symbol").takeIf { it.isNotBlank() && it != "null" }
                )
            }.getOrElse { warnings += "Agent memory summary could not be parsed."; null }
        } else {
            warnings += "Agent memory summary unavailable (HTTP ${memoryResponse.code})."
            null
        }

        val providerResponse = request("/api/market/providers")
        val providers = if (providerResponse.code in 200..299) {
            runCatching {
                val rows = JSONObject(providerResponse.body).optJSONArray("providers") ?: JSONArray()
                buildList {
                    for (i in 0 until rows.length()) {
                        val item = rows.optJSONObject(i) ?: continue
                        add(NativeProvider(
                            id = item.optString("id"),
                            lastStatus = if (item.isNull("lastStatus")) null else item.optInt("lastStatus"),
                            lastError = item.optString("lastErrorClass").takeIf { it.isNotBlank() && it != "null" },
                            lastSuccessAt = item.optString("lastSuccessAt").takeIf { it.isNotBlank() && it != "null" }
                        ))
                    }
                }
            }.getOrElse { warnings += "Provider registry could not be parsed."; emptyList() }
        } else {
            warnings += "Provider registry unavailable (HTTP ${providerResponse.code})."
            emptyList()
        }

        NativeDashboard(ticker, candles, agents, providers, warnings, timeframeCandles, council = council, agentMemory = agentMemory, portfolioTickers = portfolioTickers)
    }

    private data class HttpResult(val code: Int, val body: String, val provider: String?)

    private fun request(path: String): HttpResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                instanceFollowRedirects = false
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText().take(1_000_000) }.orEmpty()
            HttpResult(status, body, connection.getHeaderField("x-eti-provider"))
        } catch (error: Exception) {
            HttpResult(0, error.message?.take(160).orEmpty(), null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}
