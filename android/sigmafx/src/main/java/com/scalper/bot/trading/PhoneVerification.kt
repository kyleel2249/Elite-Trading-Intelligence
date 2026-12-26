package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import com.scalper.bot.AppGraph
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.DirectMarketData
import com.scalper.bot.data.HttpResult
import com.scalper.bot.data.VenueCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Keeps the phone's verification runs across restarts and reads Bitget with the keys saved on this device. */
object PhoneVerification {
    private const val KEY = "runs"
    private const val KEEP = 50
    private var prefs: SharedPreferences? = null
    private val runs = LinkedHashMap<String, JSONObject>()
    private val advancing = Mutex()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences("phone_verification", Context.MODE_PRIVATE)
        val saved = runCatching { JSONArray(prefs?.getString(KEY, "[]")) }.getOrNull() ?: return
        for (i in 0 until saved.length()) saved.optJSONObject(i)?.let { runs[it.optString("clientOrderId")] = it }
    }

    @Synchronized
    private fun save() {
        while (runs.size > KEEP) runs.remove(runs.keys.first())
        prefs?.edit()?.putString(KEY, JSONArray(runs.values.toList()).toString())?.apply()
    }

    /** Changes one run and saves it. Recording must never interrupt an order. */
    @Synchronized
    fun update(clientOrderId: String, change: (JSONObject) -> Unit) {
        runCatching { runs[clientOrderId]?.let { change(it); save() } }
    }

    @Synchronized
    fun begin(run: JSONObject) {
        runCatching { runs[run.getString("clientOrderId")] = run; save() }
    }

    @Synchronized
    fun report(): List<VerificationRun> = runs.values.mapNotNull { runCatching { PhoneVerifier.view(it) }.getOrNull() }.sortedByDescending { it.createdAt }

    private suspend fun credentials(): VenueCredentials? = withContext(Dispatchers.IO) { AppGraph.secureStore?.credentials("bitget") }

    private fun reader(c: VenueCredentials): suspend (String) -> HttpResult = { path -> BitgetGateway(DefaultDirectHttp, c).send("GET", path) }

    suspend fun advance() = advancing.withLock {
        val open = synchronized(this) { runs.values.filter { it.optBoolean("open") }.map { it.getString("clientOrderId") to JSONObject(it.toString()) } }
        if (open.isEmpty()) return@withLock
        val read = reader(credentials() ?: return@withLock)
        for ((id, copy) in open) {
            try {
                PhoneVerifier.advance(copy, System.currentTimeMillis(), read)
                synchronized(this) { runs[id] = copy; save() }
            } catch (c: CancellationException) { throw c } catch (_: Exception) { }
        }
    }

    /** Can this phone reach Bitget? Reads only; places no order. */
    suspend fun probe(symbol: String = TradingUniverse.ONLY_SYMBOL): List<String> {
        suspend fun line(name: String, call: suspend () -> HttpResult): String = try {
            val r = call()
            val code = runCatching { JSONObject(r.body).optString("code") }.getOrNull().orEmpty()
            if (r.code == 200 && code == "00000") "phone $name: PASSED" else "phone $name: FAILED (HTTP ${r.code} code ${code.ifEmpty { "none" }})"
        } catch (c: CancellationException) { throw c } catch (e: Exception) { "phone $name: FAILED (${e.message ?: e.javaClass.simpleName})" }
        val out = ArrayList<String>()
        out += line("market price") { ApiClient.getUrl(DirectMarketData.tickersUrl("bitget")!!) }
        val c = credentials() ?: return out + "phone account reads: FAILED (no Bitget keys saved in the API vault)"
        val read = reader(c)
        out += line("open positions") { read("/api/v2/mix/position/all-position?productType=USDT-FUTURES&marginCoin=USDT") }
        out += line("position history") { read("/api/v2/mix/position/history-position?productType=USDT-FUTURES&symbol=$symbol&limit=5") }
        out += line("fill history") { read("/api/v2/mix/order/fill-history?productType=USDT-FUTURES&symbol=$symbol&limit=5") }
        return out
    }
}
