package com.scalper.bot.agents

import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.HttpResult
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.ForexMarketUniverse
import java.util.concurrent.ConcurrentHashMap

/** The backend's market intelligence for one contract, reused for a minute so a long pair scan stays within limits. */
object IntelligenceFeed {
    private const val TTL_MS = 60_000L
    private class Held(val atMs: Long, val response: HttpResult)
    private val held = ConcurrentHashMap<String, Held>()

    suspend fun get(symbol: String): HttpResult {
        // An FX pair is sent as its six-letter code ("AUDCAD.s" -> "AUDCAD"): stripping the suffix's dot would hide it from the backend's pair lookup.
        val pair = ForexMarketUniverse.canonicalForexPair(symbol.replace("/", ""))
        val key = if (ForexMarketUniverse.legs(pair) != null) pair else symbol.uppercase().filter { it.isLetterOrDigit() }
        val now = System.currentTimeMillis()
        held[key]?.takeIf { now - it.atMs < TTL_MS }?.let { return it.response }
        val response = ApiClient.get("/api/intelligence?symbol=$key", AuthRepository.idToken())
        // Failures are not held: the next pass asks again.
        if (response.code == 200) held[key] = Held(now, response)
        return response
    }
}
