package com.scalper.bot.trading

import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Weekend research rankings are advisory only. A ranking may prioritize agents and symbols for scanning, but it must
 * never suppress a fresh, independently validated entry or hold orders because the scheduler was late/offline.
 * Execution, session, evidence-family and server-side risk gates remain authoritative.
 */
object RankingPolicy {
    const val RETEST_STRATEGY = "FOREX:MTF_BREAK_RETEST"
    const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000
    private const val REFRESH_MS = 5L * 60 * 1000

    data class Snapshot(val bootstrapping: Boolean, val generatedAt: Long, val eligible: Set<String>)

    @Volatile private var snapshot: Snapshot? = null
    @Volatile private var fetchedAt = 0L

    /** The ranked strategy a phone strategy id belongs to, or null when that strategy is not ranked. */
    fun rankedStrategy(strategyId: String?): String? =
        if (strategyId == RETEST_STRATEGY) RETEST_STRATEGY else null

    /** Ranking never vetoes an otherwise valid entry; null means continue through normal execution gates. */
    fun decide(s: Snapshot?, symbol: String, nowMs: Long): String? = null

    fun parse(body: String): Snapshot? = try {
        val o = JSONObject(body)
        if (!o.optBoolean("ok", false)) {
            null
        } else {
            val set = HashSet<String>()
            val arr = o.optJSONArray("eligible")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    if (e.optString("strategyId") == RETEST_STRATEGY) set.add(e.optString("symbol").uppercase())
                }
            }
            Snapshot(o.optBoolean("bootstrapping", false), o.optLong("generatedAt", 0L), set)
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun refresh(nowMs: Long) {
        if (!BackendConfig.isConfigured) return
        val token = AuthRepository.idToken() ?: return
        try {
            val response = ApiClient.get("/api/strategy/ranking", token)
            if (response.code == 200) {
                parse(response.body)?.let { snapshot = it; fetchedAt = nowMs }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // keep the last confirmed ranking
        }
    }

    /** Retains a best-effort refresh for ranking telemetry; never blocks an order. */
    suspend fun liveRefusal(strategyId: String?, symbol: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (rankedStrategy(strategyId) == null) return null
        if (snapshot == null || nowMs - fetchedAt > REFRESH_MS) refresh(nowMs)
        return decide(snapshot, symbol, nowMs)
    }
}
