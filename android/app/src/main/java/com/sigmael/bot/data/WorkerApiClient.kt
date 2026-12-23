package com.sigmael.bot.data

import com.sigmael.bot.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class ApiConnectivity(
    val connected: Boolean,
    val detail: String,
    val checkedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Public, read-only connectivity probe. It deliberately has no order methods,
 * credential storage, or execution-token support.
 */
class WorkerApiClient(
    private val baseUrl: String = BuildConfig.WEB_APP_URL
) {
    suspend fun checkProviders(): ApiConnectivity = withContext(Dispatchers.IO) {
        val endpoint = baseUrl.trimEnd('/') + "/api/agents/providers"
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/json")
                instanceFollowRedirects = false
            }
            val status = connection.responseCode
            if (status in 200..299) {
                ApiConnectivity(true, "Worker API responding · HTTP $status")
            } else {
                ApiConnectivity(false, "Worker API returned HTTP $status")
            }
        } catch (error: Exception) {
            ApiConnectivity(false, error.message?.take(100) ?: "Connection unavailable")
        } finally {
            connection?.disconnect()
        }
    }
}
