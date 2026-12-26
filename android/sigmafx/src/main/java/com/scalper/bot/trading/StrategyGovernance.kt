package com.scalper.bot.trading

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One approval standard for every bot, agent and strategy, in Live. Pure Kotlin.
 * Every strategy needs a clean record and a valid evidence ballot. Live additionally needs independent out-of-sample evidence and a passing forward test.
 */
object ApprovalStandard {
    /** Independent directional evidence families that must agree before any order. */
    const val MIN_DIRECTIONAL_FAMILIES = 2
    /** Fees plus slippage plus half-spread for one round trip, as used by [DeptBacktester]. */
    const val ROUND_TRIP_COST_PCT = 2 * DeptBacktester.FEE_PCT_PER_SIDE + 2 * (DeptBacktester.SLIPPAGE_PCT + DeptBacktester.HALF_SPREAD_PCT)
    /** Consecutive losses after which an unreviewed Critic loss blocks the strategy. */
    const val CRITIC_LOSS_STREAK = 3
    const val BALLOT_TTL_MS = 2 * 60_000L

    /** Server-matching directional evidence quorum for each session. */
    fun minDirectionalFamilies(session: String?): Int = when (session?.uppercase(Locale.ROOT)) {
        "NEW_YORK" -> 4
        "LONDON", "ASIA" -> 3
        else -> 4
    }

    fun describe(): String =
        "Every strategy order needs a clean record, Critic review, session-specific independent evidence quorum " +
            "(4 New York / 3 London and Asia), execution and risk gates. Live also needs profitable out-of-sample results, " +
            "promotion and a passing forward test."

}

data class GovernanceCheck(val name: String, val passed: Boolean, val detail: String = "")

data class GovernanceVerdict(val checks: List<GovernanceCheck>) {
    val passed: Boolean get() = checks.all { it.passed }
    val reasons: List<String> get() = checks.filter { !it.passed }.map { "${it.name}: ${it.detail}" }
}

/** The six evidence families. Only the first four vote on direction; the last two are mandatory pass/fail gates. */
enum class EvidenceFamily(val key: String, val directional: Boolean) {
    MARKET_STRUCTURE("market_structure", true),
    LIQUIDITY("liquidity_behaviour", true),
    MOMENTUM_VOLUME("momentum_volume", true),
    ORDER_FLOW("order_flow", true),
    EXECUTION("execution_conditions", false),
    RISK_REGIME("risk_market_regime", false)
}

data class FamilyVote(val family: EvidenceFamily, val confirmed: Boolean, val signals: List<String>)

/** What each family said for one order. Indicators are details inside a family and never separate votes. */
class EvidenceBallot(val source: String, val votes: List<FamilyVote>) {
    private val confirmedDirectional get() = votes.filter { it.family.directional && it.confirmed && it.signals.isNotEmpty() }

    fun check(session: String? = null): List<GovernanceCheck> {
        val count = confirmedDirectional.size
        val required = ApprovalStandard.minDirectionalFamilies(session)
        val out = ArrayList<GovernanceCheck>()
        votes.forEach { v ->
            out += GovernanceCheck("Evidence family ${v.family.key}", v.confirmed && v.signals.isNotEmpty(),
                if (v.confirmed && v.signals.isNotEmpty()) v.signals.joinToString("; ") else "not confirmed")
        }
        out += GovernanceCheck("Directional family quorum", count >= required,
            "$count of $required required (${confirmedDirectional.joinToString { it.family.key }.ifEmpty { "none" }})")
        votes.filter { !it.family.directional }.forEach { v ->
            out += GovernanceCheck("Mandatory gate ${v.family.key}", v.confirmed, if (v.confirmed) "passed" else "not passed")
        }
        return out
    }
}

object EvidenceFamilies {
    private fun has(tags: List<String>, vararg parts: String) =
        tags.filter { !it.endsWith("_proxy") }.filter { t -> parts.any { t.contains(it) } }

    /** Maps a strategy's own tags to families. Candle-only proxies are listed in the ballot but never count as evidence. */
    fun fromTags(source: String, tags: List<String>, executionOk: Boolean, riskOk: Boolean): EvidenceBallot {
        fun vote(f: EvidenceFamily, signals: List<String>) = FamilyVote(f, signals.isNotEmpty(), signals)
        return EvidenceBallot(source, listOf(
            vote(EvidenceFamily.MARKET_STRUCTURE, has(tags, "htf_bias", "bos", "choch", "structure", "trend")),
            vote(EvidenceFamily.LIQUIDITY, has(tags, "sweep", "liquidity", "rejection", "reclaim", "retest")),
            vote(EvidenceFamily.MOMENTUM_VOLUME, has(tags, "fvg", "order_block", "breakout", "volume", "vwap", "displacement", "momentum", "magic")),
            vote(EvidenceFamily.ORDER_FLOW, has(tags, "cvd", "tape", "depth", "book_imbalance", "absorption")),
            FamilyVote(EvidenceFamily.EXECUTION, executionOk, if (executionOk) listOf("fresh price and spread checked before the order") else emptyList()),
            FamilyVote(EvidenceFamily.RISK_REGIME, riskOk, if (riskOk) listOf("risk, position and session checks passed") else emptyList())
        ))
    }

    /** From the agent cycle's session evidence, mirroring the backend's family rules. */
    fun fromSession(
        source: String, structure: Boolean, liquidity: Boolean, momentum: Boolean, orderFlow: Boolean, executionOk: Boolean, riskOk: Boolean
    ): EvidenceBallot = EvidenceBallot(source, listOf(
        FamilyVote(EvidenceFamily.MARKET_STRUCTURE, structure, if (structure) listOf("15m structure and bias") else emptyList()),
        FamilyVote(EvidenceFamily.LIQUIDITY, liquidity, if (liquidity) listOf("liquidity sweep and reclaim") else emptyList()),
        FamilyVote(EvidenceFamily.MOMENTUM_VOLUME, momentum, if (momentum) listOf("displacement and fair value gap") else emptyList()),
        FamilyVote(EvidenceFamily.ORDER_FLOW, orderFlow, if (orderFlow) listOf("CVD and tape aggression") else emptyList()),
        FamilyVote(EvidenceFamily.EXECUTION, executionOk, if (executionOk) listOf("spread and slippage measured") else emptyList()),
        FamilyVote(EvidenceFamily.RISK_REGIME, riskOk, if (riskOk) listOf("session risk and regime allowed") else emptyList())
    ))
}

/** Ballots prepared by the code that found the signal, consumed once by the order path. */
object OrderBallots {
    private class Held(val ballot: EvidenceBallot, val atMs: Long)
    private val held = HashMap<String, Held>()

    @Synchronized fun put(symbol: String, ballot: EvidenceBallot, nowMs: Long = System.currentTimeMillis()) { held[symbol] = Held(ballot, nowMs) }

    /** The held ballot without consuming it. */
    @Synchronized
    fun peek(symbol: String, nowMs: Long = System.currentTimeMillis()): EvidenceBallot? =
        held[symbol]?.takeIf { nowMs - it.atMs <= ApprovalStandard.BALLOT_TTL_MS }?.ballot

    @Synchronized
    fun take(symbol: String, nowMs: Long = System.currentTimeMillis()): EvidenceBallot? =
        held.remove(symbol)?.takeIf { nowMs - it.atMs <= ApprovalStandard.BALLOT_TTL_MS }?.ballot
}

/**
 * Strategies that were rejected and must not return by themselves. Spec rejections (failed the Breaker or was demoted on
 * real results) block the strategy everywhere, whatever the symbol or market regime. Pair rejections (failed validation)
 * block Live only. Only [release] ends a rejection, on the user's request.
 */
data class Rejection(val key: String, val reason: String, val source: String, val atMs: Long, val liveOnly: Boolean)

object RejectedRegistry {
    private var entries: Map<String, Rejection> = emptyMap()
    private var store: ((String) -> Unit)? = null

    /**
     * True when the Breaker had too few sealed trades to judge the idea. Losses in a window of such a sample are noise;
     * only a drawdown beyond the limit still counts against it.
     */
    fun isInconclusive(reason: String): Boolean =
        reason.substringAfter("BREAKER: ").startsWith("inconclusive:") && "drawdown " !in reason.substringAfter(';', "")

    /** Pair bans from thin, unclassified or technical evidence are not genuine performance failures. */
    private fun thinDataPairBan(r: Rejection): Boolean {
        if (!r.key.startsWith("PAIR:")) return false
        val reason = r.reason.lowercase()
        return reason.startsWith("no candle history") ||
            Regex("^only \\d+ historical trades").containsMatchIn(reason) ||
            Regex("(historical|validation|unseen|out-of-sample) period has \\d+ trades").containsMatchIn(reason) ||
            reason.contains("insufficient evidence") || reason.contains("too few trades") ||
            reason.contains("not enough trades") || reason.contains("regime coverage") ||
            reason.contains("market regimes could not be classified") ||
            Regex("(trending|ranging|volatile) regime").containsMatchIn(reason) ||
            reason.contains("insufficient regimes") || reason.contains("market condition") ||
            reason.contains("technical/data") || reason.contains("data unavailable")
    }

    fun specKey(fingerprint: String) = "SPEC:$fingerprint"
    fun pairKey(dept: TradingDept, symbol: String) = "PAIR:${dept.name}:$symbol"

    @Synchronized
    fun attach(saved: String?, save: (String) -> Unit) {
        store = save
        val loaded = saved?.let { decode(it) } ?: emptyMap()
        // Older builds banned a strategy for good when the Breaker merely had too few sealed trades to judge it.
        entries = loaded.filterValues { !(it.key.startsWith("SPEC:") && isInconclusive(it.reason)) && !thinDataPairBan(it) }
        if (entries.size != loaded.size) save(encode(entries.values))
    }

    /** The first rejection stands; later failures never rewrite the record. */
    @Synchronized
    fun reject(key: String, reason: String, source: String, liveOnly: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (key in entries) return
        entries = entries + (key to Rejection(key, reason.take(300), source, nowMs, liveOnly))
        store?.invoke(encode(entries.values))
    }

    /** Why [key] is blocked for the account mode, or null. */
    @Synchronized
    fun blocked(key: String, live: Boolean): Rejection? = entries[key]?.takeIf { !it.liveOnly || live }

    @Synchronized fun get(key: String): Rejection? = entries[key]
    @Synchronized fun all(): List<Rejection> = entries.values.sortedByDescending { it.atMs }

    @Synchronized
    fun release(key: String) {
        if (key !in entries) return
        entries = entries - key
        store?.invoke(encode(entries.values))
    }

    @Synchronized fun clear() { entries = emptyMap() }

    internal fun encode(list: Collection<Rejection>): String = JSONArray().also { a ->
        list.forEach { a.put(JSONObject().put("k", it.key).put("r", it.reason).put("s", it.source).put("at", it.atMs).put("live", it.liveOnly)) }
    }.toString()

    internal fun decode(text: String): Map<String, Rejection>? = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Rejection(o.getString("k"), o.getString("r"), o.getString("s"), o.getLong("at"), o.getBoolean("live"))
        }.associateBy { it.key }
    }.getOrNull()
}

/** What the Critic knows about a strategy at the moment it asks to trade. */
data class CriticInput(
    val demoted: Boolean,
    /** Newest last: true for a losing trade. */
    val recentLosses: List<Boolean>,
    /** A loss of this strategy is still waiting in the Critic's queue. */
    val lossAwaitingReview: Boolean
)

object CriticGate {
    fun review(i: CriticInput): List<GovernanceCheck> {
        val streak = i.recentLosses.reversed().takeWhile { it }.size
        return listOf(
            GovernanceCheck("Critic: strategy standing", !i.demoted, if (i.demoted) "demoted on realised results" else "not demoted"),
            GovernanceCheck("Critic: loss review", !(streak >= ApprovalStandard.CRITIC_LOSS_STREAK && i.lossAwaitingReview),
                if (streak >= ApprovalStandard.CRITIC_LOSS_STREAK && i.lossAwaitingReview) "$streak losses in a row and the Critic has not finished diagnosing them"
                else "losing streak $streak, nothing waiting for review")
        )
    }
}
