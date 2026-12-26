package com.scalper.bot.trading

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class ForexPairSelection(val scalping:List<String>,val day:List<String>) {
    val all:List<String> get()=(scalping+day).distinct()
}

/** CFD/spot selection is intentionally empty: Sigmael Auto Trade trades only GBPUSDUSDT perpetual. */
object ForexPairStore {
    val REQUIRED:List<String> = emptyList()
    fun withRequired(@Suppress("UNUSED_PARAMETER") values:List<String>):List<String> = emptyList()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private fun clean(@Suppress("UNUSED_PARAMETER") values:List<String>):List<String> = emptyList()
    private fun saved(@Suppress("UNUSED_PARAMETER") value:String?):List<String> = emptyList()
    var selection by mutableStateOf(ForexPairSelection(emptyList(),emptyList()))
        private set
    var serverStatus by mutableStateOf("")
        private set

    fun update(@Suppress("UNUSED_PARAMETER") next:ForexPairSelection) {
        selection=ForexPairSelection(emptyList(),emptyList())
        TradingSettings.forexScalpPairs=""
        TradingSettings.forexDayPairs=""
        sync()
    }
    private suspend fun postSelection(token:String) {
        val body=JSONObject().put("scalping",JSONArray()).put("day",JSONArray()).toString()
        val response=ApiClient.postJson("/api/settings/forex-pairs",body,token)
        serverStatus=if(response.code in 200..299) "Non-perpetual Forex instruments disabled; GBPUSDUSDT perpetual only."
            else "CFD selection sync failed (${response.code}); server-side order gate remains authoritative."
    }
    fun sync() {
        TradingSettings.forexScalpPairs=""
        TradingSettings.forexDayPairs=""
        if(!BackendConfig.isConfigured) { serverStatus="CFD/spot trading disabled locally; GBPUSDUSDT perpetual only."; return }
        scope.launch {
            serverStatus="Syncing disabled CFD/spot selection..."
            try {
                val token=AuthRepository.idToken()
                if(token==null) { serverStatus="Sign in to sync disabled CFD/spot selection."; return@launch }
                postSelection(token)
            } catch(e:Exception) { serverStatus="CFD/spot selection sync unavailable; server-side order gate remains authoritative." }
        }
    }
}
