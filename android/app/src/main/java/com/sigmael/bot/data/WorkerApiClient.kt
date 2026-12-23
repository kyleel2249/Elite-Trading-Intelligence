package com.sigmael.bot.data

import com.sigmael.bot.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
    val mandate: String
)

data class NativeProvider(
    val id: String,
    val lastStatus: Int?,
    val lastError: String?,
    val lastSuccessAt: String?
)

data class NativeDashboard(
    val ticker: NativeMarketTicker?,
    val candles: List<NativeCandle>,
    val agents: List<NativeAgent>,
    val providers: List<NativeProvider>,
    val warnings: List<String>,
    val timeframeCandles: Map<String, List<NativeCandle>> = emptyMap(),
    val receivedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Typed native client for public/read-only Worker endpoints.
 *
 * No execution token, broker key, order submission, or credential persistence
 * is implemented here. Private portfolio routes remain unavailable until a
 * dedicated native authentication/session contract is added server-side.
 */
class WorkerApiClient(
    private val baseUrl: String = BuildConfig.WEB_APP_URL
) {
    suspend fun checkProviders(): ApiConnectivity = withContext(Dispatchers.IO) {
        val response = request("/api/market/providers")
        if (response.code in 200..299) {
            ApiConnectivity(true, "Worker API responding · exchange registry available")
        } else {
            ApiConnectivity(false, "Worker API returned HTTP ${response.code}")
        }
    }

    suspend fun loadDashboard(symbol: String = "BTCUSDT"): NativeDashboard = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{5,20}"))) { "Invalid market symbol" }
        val warnings = mutableListOf<String>()

        val tickerResponse = request("/api/market/ticker?venue=bybit&market=futures&symbol=" + enc(symbol))
        val ticker = if (tickerResponse.code in 200..299) {
            runCatching {
                val j = JSONObject(tickerResponse.body)
                NativeMarketTicker(
                    symbol = j.optString("symbol", symbol),
                    provider = tickerResponse.provider ?: "unknown",
                    lastPrice = j.optDouble("lastPrice", Double.NaN),
                    priceChangePercent = j.optDouble("priceChangePercent", Double.NaN),
                    highPrice = j.optDouble("highPrice", Double.NaN),
                    lowPrice = j.optDouble("lowPrice", Double.NaN),
                    volume = j.optDouble("volume", Double.NaN)
                ).takeIf { it.lastPrice.isFinite() && it.lastPrice > 0.0 }
            }.getOrNull().also { if (it == null) warnings += "Ticker response was invalid." }
        } else {
            warnings += "Ticker unavailable (HTTP ${tickerResponse.code})."
            null
        }

        fun loadCandles(interval: String, limit: Int): List<NativeCandle> {
            val response = request("/api/market/klines?venue=bybit&market=futures&symbol=" + enc(symbol) + "&interval=" + interval + "&limit=" + limit)
            if (response.code !in 200..299) {
                warnings += "${interval} candles unavailable (HTTP ${response.code})."
                return emptyList()
            }
            return runCatching {
                val array = JSONArray(response.body)
                buildList {
                    for (i in 0 until array.length()) {
                        val row = array.optJSONArray(i) ?: continue
                        if (row.length() < 6) continue
                        val candle = NativeCandle(row.optLong(0), row.optDouble(1, Double.NaN),
                            row.optDouble(2, Double.NaN), row.optDouble(3, Double.NaN),
                            row.optDouble(4, Double.NaN), row.optDouble(5, Double.NaN))
                        if (listOf(candle.open, candle.high, candle.low, candle.close, candle.volume).all { it.isFinite() } &&
                            candle.open > 0 && candle.high >= maxOf(candle.open, candle.close, candle.low) &&
                            candle.low <= minOf(candle.open, candle.close, candle.high) && candle.volume >= 0) add(candle)
                    }
                }.sortedBy { it.openedAt }.distinctBy { it.openedAt }
            }.getOrElse { warnings += "${interval} candle payload could not be parsed."; emptyList() }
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
                        add(NativeAgent(item.optString("id"), item.optString("name"), item.optString("mandate")))
                    }
                }
            }.getOrElse { warnings += "Agent roster could not be parsed."; emptyList() }
        } else {
            warnings += "Agent roster unavailable (HTTP ${agentsResponse.code})."
            emptyList()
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

        NativeDashboard(ticker, candles, agents, providers, warnings, timeframeCandles)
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
