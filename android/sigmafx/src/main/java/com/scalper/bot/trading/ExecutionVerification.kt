package com.scalper.bot.trading

import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

data class VerificationStage(val stage: String, val status: String, val at: Long, val reason: String?)
data class VerificationRun(val clientOrderId: String, val symbol: String, val side: String, val outcome: String, val createdAt: Long, val stages: List<VerificationStage>)
data class StageTotals(val stage: String, val passed: Int, val failed: Int, val pending: Int, val lastFailure: String?)
data class VerificationReport(val runs: List<VerificationRun>, val totals: List<StageTotals>, val verified: Int)

/** The server's end-to-end execution record. The app only reads it and asks the server to re-check Bitget. */
object ExecutionVerification {
    private const val ADVANCE_EVERY_MS = 60_000L
    private const val PATH = "/api/verification"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastAdvance = 0L

    private fun text(j: JSONObject, key: String): String? = if (j.isNull(key)) null else j.optString(key).takeIf { it.isNotEmpty() }

    fun parse(body: String): VerificationReport? {
        val root = runCatching { JSONObject(body) }.getOrNull()?.takeIf { it.optBoolean("ok", false) } ?: return null
        val summary = root.optJSONObject("summary") ?: return null
        val runs = root.optJSONArray("runs") ?: return null
        val totals = summary.optJSONArray("stages") ?: return null
        return VerificationReport(
            (0 until runs.length()).map { i ->
                val r = runs.getJSONObject(i)
                val stages = r.getJSONArray("stages")
                VerificationRun(r.optString("clientOrderId"), r.optString("symbol"), r.optString("side"), r.optString("outcome"), r.optLong("createdAt"),
                    (0 until stages.length()).map { k ->
                        val s = stages.getJSONObject(k)
                        VerificationStage(s.optString("stage"), s.optString("status"), s.optLong("at"), text(s, "reason"))
                    })
            },
            (0 until totals.length()).map { i ->
                val s = totals.getJSONObject(i)
                StageTotals(s.optString("stage"), s.optInt("PASSED"), s.optInt("FAILED"), s.optInt("PENDING"),
                    s.optJSONObject("lastFailure")?.let { text(it, "reason") })
            },
            summary.optInt("verified")
        )
    }

    suspend fun load(): VerificationReport? {
        if (!BackendConfig.isConfigured) return null
        return try {
            val r = ApiClient.get(PATH, AuthRepository.idToken())
            if (r.code == 200) parse(r.body) else null
        } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
    }

    suspend fun advance(): Boolean = post(JSONObject().put("action", "advance"))?.first == 200

    /** Read-only market-data and account reads through the server. Places no order. */
    suspend fun probe(): List<String> {
        val reply = post(JSONObject().put("action", "probe")) ?: return listOf("The server could not be reached.")
        val checks = runCatching { JSONObject(reply.second).getJSONArray("checks") }.getOrNull()
            ?: return listOf("The server returned HTTP ${reply.first}.")
        return (0 until checks.length()).map { i ->
            val c = checks.getJSONObject(i)
            "${c.optString("check").replace('_', ' ')}: ${c.optString("status")}${text(c, "reason")?.let { " ($it)" } ?: ""}"
        }
    }

    fun advanceIfDue(now: Long) {
        if (!BackendConfig.isConfigured || now - lastAdvance < ADVANCE_EVERY_MS) return
        lastAdvance = now
        scope.launch { advance() }
    }

    fun reportBlocked(clientOrderId: String, symbol: String, side: String, strategyId: String?, evidence: JSONObject?, reason: String) {
        if (!BackendConfig.isConfigured) return
        val body = JSONObject().put("action", "blocked").put("clientOrderId", clientOrderId).put("symbol", symbol).put("side", side)
            .put("strategyId", strategyId ?: JSONObject.NULL).put("sessionEvidence", evidence ?: JSONObject.NULL).put("reason", reason.take(300))
        scope.launch { post(body) }
    }

    private suspend fun post(body: JSONObject): Pair<Int, String>? {
        if (!BackendConfig.isConfigured) return null
        return try {
            val r = ApiClient.postJson(PATH, body.toString(), AuthRepository.idToken())
            r.code to r.body
        } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
    }
}
