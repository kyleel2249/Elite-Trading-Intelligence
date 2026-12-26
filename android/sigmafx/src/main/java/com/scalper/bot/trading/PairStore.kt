package com.scalper.bot.trading

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Saves the pair selection on the device and copies it to the server, which refuses orders outside it. */
object PairStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var syncJob: Job? = null
    private const val RETRY_MS = 60_000L

    var selection by mutableStateOf(TradingUniverse.selection)
        private set
    var serverStatus by mutableStateOf("")
        private set

    fun init() {
        val scalping = TradingSettings.scalpPairs
        val day = TradingSettings.dayPairs
        if (scalping != null && day != null) {
            val requested = PairSelection(scalping.split(','), day.split(','))
            val cleaned = PairSelection(TradingUniverse.clean(requested.scalping), TradingUniverse.clean(requested.day))
            // Migrate a legacy selection containing only crypto/metals to the Forex default. An intentional empty selection stays empty.
            val legacyOnlyNonForex = requested.all.isNotEmpty() && cleaned.all.isEmpty()
            val next = if (legacyOnlyNonForex) TradingUniverse.defaultSelection else cleaned
            apply(next)
            if (legacyOnlyNonForex) {
                TradingSettings.scalpPairs = selection.scalping.joinToString(",")
                TradingSettings.dayPairs = selection.day.joinToString(",")
            }
            // Only a selection the user actually made is pushed; legacy non-Forex selections are migrated above.
            sync()
        }
    }

    private fun apply(next: PairSelection) {
        TradingUniverse.select(next)
        selection = TradingUniverse.selection
    }

    fun update(next: PairSelection) {
        apply(next)
        TradingSettings.scalpPairs = selection.scalping.joinToString(",")
        TradingSettings.dayPairs = selection.day.joinToString(",")
        sync()
    }

    /** Retries until the server confirms; a newer selection replaces the pending one. */
    @Synchronized
    fun sync() {
        syncJob?.cancel()
        if (!BackendConfig.isConfigured) return
        syncJob = scope.launch {
            serverStatus = "Saving selection to the server..."
            while (true) {
                val saved = try {
                    val token = AuthRepository.idToken()
                    token != null && ApiClient.postJson(
                        "/api/settings/pairs",
                        JSONObject().put("symbols", JSONArray(TradingUniverse.symbols)).toString(), token
                    ).code in 200..299
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (saved) break
                serverStatus = "Not saved on the server yet (check sign-in and connection). Server orders follow the previous selection."
                delay(RETRY_MS)
            }
            serverStatus = "Server has this selection."
        }
    }
}
