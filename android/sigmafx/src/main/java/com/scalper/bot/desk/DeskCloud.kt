package com.scalper.bot.desk

import android.util.Log
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Optional backup of the desk state (agents, verified outcomes, events) to the backend's D1 database through
 * `/api/desk-state`, so a reinstall or second device keeps weeks of results. Degrades to a no-op when the backend is not
 * configured. Open forward trades stay local: they are short-lived and tied to this device's candles.
 */
object DeskCloud {
    private const val TAG = "DeskCloud"
    private const val MAX_CHARS = 900_000
    private const val PATH = "/api/desk-state"

    val available: Boolean get() = BackendConfig.isConfigured

    suspend fun push(text: String, nowMs: Long): Boolean {
        if (!available || text.length > MAX_CHARS) return false
        return try {
            val body = JSONObject().put("text", text).put("updatedMs", nowMs).toString()
            val r = ApiClient.postJson(PATH, body, AuthRepository.idToken())
            if (r.code !in 200..299) Log.w(TAG, "push failed: HTTP ${r.code}")
            r.code in 200..299
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "push failed", e)
            false
        }
    }

    suspend fun pull(): String? {
        if (!available) return null
        return try {
            val r = ApiClient.get(PATH, AuthRepository.idToken())
            if (r.code !in 200..299) {
                Log.w(TAG, "pull failed: HTTP ${r.code}")
                null
            } else JSONObject(r.body).optString("text").takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "pull failed", e)
            null
        }
    }
}
