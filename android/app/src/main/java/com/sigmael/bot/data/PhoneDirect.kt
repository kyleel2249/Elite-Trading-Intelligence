package com.sigmael.bot.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.sigmael.bot.domain.AccountOverview
import com.sigmael.bot.domain.BitgetDirect
import com.sigmael.bot.domain.BitgetDirectException
import com.sigmael.bot.domain.BitgetKeys
import com.sigmael.bot.domain.DeskStyle
import com.sigmael.bot.domain.DirectOrder
import com.sigmael.bot.domain.DirectPosition
import com.sigmael.bot.domain.OrderTicket
import com.sigmael.bot.domain.TradeRules
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val ALIAS = "sigmael_bitget_keys"
private const val MAX_AGENT_POSITIONS = 3

/** One cycle or order at a time across the screen and the foreground service. */
private val trading = Mutex()

/** Bitget keys and phone-direct settings. Keys are encrypted by a key that never leaves Android Keystore. */
class PhoneDirect(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("phone_direct", Context.MODE_PRIVATE)

    val hasKeys get() = prefs.contains("keys")
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false) && hasKeys
        set(value) = prefs.edit().putBoolean("enabled", value).apply()
    var agentsOn: Boolean
        get() = prefs.getBoolean("agentsOn", false)
        set(value) = prefs.edit().putBoolean("agentsOn", value).apply()
    /** True while a position or order may still need its trailing stop. */
    var watching: Boolean
        get() = prefs.getBoolean("watching", false)
        set(value) = prefs.edit().putBoolean("watching", value).apply()
    var maxNotional: Float
        get() = prefs.getFloat("maxNotional", 100f)
        set(value) = prefs.edit().putFloat("maxNotional", value).apply()
    var maxDailyOrders: Int
        get() = prefs.getInt("maxDaily", 10)
        set(value) = prefs.edit().putInt("maxDaily", value).apply()
    val needsService get() = enabled && (agentsOn || watching)

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        )
        return generator.generateKey()
    }

    fun saveKeys(keys: BitgetKeys) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val plain = JSONObject().put("k", keys.key).put("s", keys.secret).put("p", keys.passphrase).toString().toByteArray()
        prefs.edit().putString("keys", Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)).apply()
    }

    fun forgetKeys() {
        prefs.edit().remove("keys").putBoolean("enabled", false).putBoolean("agentsOn", false).putBoolean("watching", false).apply()
    }

    /** The saved keys, or null when there are none. Throws when they exist but cannot be read. */
    fun savedKeys(): BitgetKeys? = if (hasKeys) readKeys() else null

    /** Fingerprint of the keys last copied between this store and the API vault. */
    var mirrored: String?
        get() = prefs.getString("mirrored", null)
        set(value) = prefs.edit().putString("mirrored", value).apply()

    private fun client(): BitgetDirect = BitgetDirect(readKeys())

    private fun readKeys(): BitgetKeys {
        val stored = prefs.getString("keys", null) ?: throw TradeException("Add your Bitget API keys first.")
        val keys = runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12)) }
            val json = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12)))
            BitgetKeys(json.getString("k"), json.getString("s"), json.getString("p"))
        }.getOrElse { throw TradeException("Saved keys cannot be read. Enter them again.") }
        return keys
    }

    private suspend fun <T> io(block: (BitgetDirect) -> T): T = withContext(Dispatchers.IO) {
        try {
            block(client())
        } catch (e: BitgetDirectException) {
            throw TradeException(e.message ?: "Bitget refused the request.")
        } catch (e: java.io.IOException) {
            throw TradeException("Network unavailable.")
        }
    }

    suspend fun test(): String = io { api ->
        val usdt = api.assets().optJSONObject(0)?.optString("accountEquity").orEmpty()
        "Connected from this phone. USDT futures equity: ${usdt.ifBlank { "0" }}"
    }

    suspend fun positions(): List<DirectPosition> = io { it.positions() }

    /** Balances, holdings, open and closed positions for the Assets page. Read-only. */
    suspend fun overview(): AccountOverview = io { it.overview() }

    private fun protect(api: BitgetDirect): String =
        runCatching { api.enforceTpsl().joinToString("\n") }.getOrElse { "TPSL check failed: ${it.message}" }

    suspend fun place(ticket: OrderTicket, leverage: Int, marginMode: String): String = trading.withLock {
        io { api ->
            val id = TradeRules.clientOrderId(ByteArray(12).also(SecureRandom()::nextBytes))
            val order = DirectOrder(
                ticket.symbol, ticket.buy, if (ticket.limit) ticket.limitPrice else null,
                ticket.quantity ?: throw TradeException("Enter a quantity."), ticket.takeProfit, leverage, marginMode, id
            )
            watching = true // set first: a lost reply may still have opened a position
            val orderId = api.place(order, maxNotional.toDouble())
            ("Bitget accepted the order from this phone (ID $orderId).\n" + protect(api)).trim()
        }
    }

    suspend fun close(position: DirectPosition): String = trading.withLock {
        io { api -> api.close(position); "Close sent for ${position.symbol}." }
    }

    /** Stops the phone agents, cancels pending orders and closes every Gold, GBP and EUR position. */
    suspend fun closeAll(): String = trading.withLock {
        agentsOn = false
        io { api ->
            val failures = mutableListOf<String>()
            val pending = api.pendingOrders()
            for (i in 0 until pending.length()) {
                val o = pending.getJSONObject(i)
                if (TradeRules.isAllowedPortfolioSymbol(o.optString("symbol"))) {
                    runCatching { api.cancel(o.getString("symbol"), o.getString("orderId")) }.onFailure { failures += "${o.optString("symbol")}: ${it.message}" }
                }
            }
            api.positions().filter { TradeRules.isAllowedPortfolioSymbol(it.symbol) }.forEach { p ->
                runCatching { api.close(p) }.onFailure { failures += "${p.symbol}: ${it.message}" }
            }
            if (failures.isEmpty()) "Agents stopped, orders cancelled and positions closed."
            else "Agents stopped, but check Bitget:\n" + failures.joinToString("\n")
        }
    }

    /** Keeps trailing stops in place and clears the watch flag once nothing is open. */
    suspend fun guard(): String = trading.withLock {
        io { api ->
            val note = protect(api)
            if (api.positions().isEmpty() && api.pendingOrders().length() == 0) watching = false
            note
        }
    }

    private fun today() = (System.currentTimeMillis() / 86_400_000L).toString()
    private fun ordersToday() = if (prefs.getString("day", "") == today()) prefs.getInt("dayCount", 0) else 0
    private fun countOrder() = prefs.edit().putString("day", today()).putInt("dayCount", ordersToday() + 1).commit()

    /** One agent cycle: the Worker decides from data this phone supplies; this phone signs and sends. */
    suspend fun runCycle(server: TradeApiClient, style: DeskStyle, leverage: Int, marginMode: String, once: Boolean = false): String = trading.withLock {
        io { api ->
            val assets = api.assets()
            val positions = api.rawPositions()
            val orders = api.pendingOrders()
            val responses = JSONObject()
            var plan: JSONObject? = null
            for (round in 0 until 8) {
                val reply = server.phonePlan(
                    JSONObject().put("style", style.wire).put("assets", assets).put("positions", positions).put("orders", orders).put("responses", responses)
                )
                if (reply.optBoolean("complete")) { plan = reply; break }
                val needs = reply.optJSONArray("needs") ?: JSONArray()
                if (needs.length() == 0) break
                for (i in 0 until needs.length()) needs.getString(i).let { responses.put(it, api.publicRead(it)) }
            }
            val done = plan ?: throw TradeException("The agents did not finish their analysis.")
            val open = openSymbols(positions, orders)
            val lines = mutableListOf<String>()
            val intents = done.optJSONArray("intents") ?: JSONArray()
            for (i in 0 until intents.length()) {
                val intent = intents.getJSONObject(i)
                val symbol = intent.getString("symbol")
                val refusal = when {
                    !once && !agentsOn -> "agents were stopped"
                    symbol in open -> "already has a position or order"
                    open.size >= MAX_AGENT_POSITIONS -> "position limit reached"
                    ordersToday() >= maxDailyOrders -> "daily order limit reached"
                    else -> null
                }
                if (refusal != null) { lines += "$symbol skipped: $refusal"; continue }
                val price = intent.getDouble("price")
                // The phone limit can only shrink the agents' risk-sized quantity.
                val quantity = minOf(intent.getDouble("quantity"), maxNotional / price)
                val order = DirectOrder(
                    symbol, intent.getString("side") == "buy", price, quantity,
                    intent.optDouble("takeProfit").takeIf { it.isFinite() && it > 0 }, leverage, marginMode, intent.getString("clientOrderId")
                )
                try {
                    watching = true
                    countOrder()
                    api.place(order, maxNotional.toDouble())
                    open += symbol
                    lines += "$symbol ${intent.getString("side")} order sent"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lines += "$symbol not placed: ${e.message}"
                }
            }
            if (lines.isEmpty()) {
                val outcomes = done.optJSONArray("outcomes") ?: JSONArray()
                lines += done.optString("skipped").takeIf { it.isNotBlank() && it != "null" }?.let { listOf(it) }
                    ?: (0 until outcomes.length()).map { outcomes.getJSONObject(it) }.map { "${it.optString("symbol")}: ${it.optString("reason").ifBlank { it.optString("status") }}" }
            }
            style.label + "\n" + lines.joinToString("\n")
        }
    }

    private fun openSymbols(positions: JSONArray, orders: JSONArray): MutableSet<String> {
        val open = mutableSetOf<String>()
        for (i in 0 until positions.length()) positions.optJSONObject(i)?.let { if ((it.optString("total").toDoubleOrNull() ?: 0.0) > 0) open += it.optString("symbol") }
        for (i in 0 until orders.length()) orders.optJSONObject(i)?.let { open += it.optString("symbol") }
        return open
    }
}
