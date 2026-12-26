package com.scalper.bot.trading

import org.json.JSONArray
import org.json.JSONObject

/**
 * Entry-timing interpretation of the existing Bitget order-flow snapshot.
 * Advisory only: it cannot approve, reject, or delay an otherwise eligible MTF order.
 */
enum class SniperFlowRead { SUPPORTIVE, MIXED, COUNTERFLOW, UNAVAILABLE }

data class OrderFlowSniperAssessment(
    val side: String,
    val read: SniperFlowRead,
    /** Relative evidence alignment, not a win probability or strategy-quality score. */
    val alignmentScore: Int,
    val footprintScore: Int,
    val footprintConfidence: String,
    val feedMode: String,
    val evidence: List<String>,
    val caveats: List<String>,
    val evaluatedAtMs: Long,
    val advisoryOnly: Boolean = true,
    val mayBlockExecution: Boolean = false,
    val mayDelayExecution: Boolean = false
) {
    val summary: String get() = when (read) {
        SniperFlowRead.SUPPORTIVE -> "Order flow supports $side entry timing (alignment $alignmentScore/100); advisory only."
        SniperFlowRead.MIXED -> "Order flow is mixed for $side (alignment $alignmentScore/100); advisory only."
        SniperFlowRead.COUNTERFLOW -> "Order flow currently conflicts with $side (alignment $alignmentScore/100); warning only."
        SniperFlowRead.UNAVAILABLE -> "Order-flow evidence unavailable for $side; MTF execution remains unaffected."
    }

    fun toJson(): JSONObject = JSONObject()
        .put("side", side)
        .put("read", read.name)
        .put("alignmentScore", alignmentScore)
        .put("scoreMeaning", "relative_flow_alignment_not_win_probability")
        .put("footprintScore", footprintScore)
        .put("footprintConfidence", footprintConfidence)
        .put("feedMode", feedMode)
        .put("evidence", JSONArray(evidence))
        .put("caveats", JSONArray(caveats))
        .put("evaluatedAtMs", evaluatedAtMs)
        .put("advisoryOnly", advisoryOnly)
        .put("mayBlockExecution", mayBlockExecution)
        .put("mayDelayExecution", mayDelayExecution)
}

object OrderFlowSniper {
    /** Stable correlation key derived from the durable client order ID; survives process restarts. */
    fun auditFlowId(clientOrderId: String): String = "order:$clientOrderId"
    fun realizedOutcome(netPnlUsd: Double): String = when { !netPnlUsd.isFinite() -> "UNAVAILABLE"; netPnlUsd > 0.0 -> "WIN"; netPnlUsd < 0.0 -> "LOSS"; else -> "FLAT" }

    fun evaluate(side: String, snapshot: OrderFlowSnapshot, evaluatedAtMs: Long = System.currentTimeMillis()): OrderFlowSniperAssessment {
        val normalizedSide = side.trim().uppercase()
        val footprint = snapshot.institutionalFootprint
        val expectedDirection = when (normalizedSide) { "LONG" -> 1; "SHORT" -> -1; else -> 0 }
        val evidence = footprint.evidence.map { "${it.name}: ${it.detail}" }
        val caveats = buildList {
            if (!snapshot.streaming) add("Live stream is not confirmed; observations may be REST-polled or sampled.")
            if (snapshot.tape?.complete5m != true) add("Five-minute tape coverage is incomplete or unavailable.")
            if (snapshot.tape?.exchangeClassifiedShare?.let { it < 0.999 } == true) add("Some aggressor sides were inferred rather than exchange-classified.")
            if (footprint.contradictions.isNotEmpty()) addAll(footprint.contradictions)
            add("Visible order-book liquidity can be cancelled and does not reveal all market liquidity.")
            add("Alignment is not a probability of profit and has no execution authority.")
        }
        val read = when {
            expectedDirection == 0 || footprint.status != "available" -> SniperFlowRead.UNAVAILABLE
            footprint.direction == 0 || footprint.contradictions.isNotEmpty() -> SniperFlowRead.MIXED
            footprint.direction == expectedDirection -> SniperFlowRead.SUPPORTIVE
            else -> SniperFlowRead.COUNTERFLOW
        }
        val score = when (read) {
            SniperFlowRead.SUPPORTIVE -> (50 + footprint.score / 2).coerceAtMost(95)
            SniperFlowRead.COUNTERFLOW -> (50 - footprint.score / 2).coerceAtLeast(5)
            SniperFlowRead.MIXED, SniperFlowRead.UNAVAILABLE -> 50
        }
        return OrderFlowSniperAssessment(normalizedSide.ifBlank { "UNKNOWN" }, read, score, footprint.score, footprint.confidence,
            if (snapshot.streaming) "BITGET_STREAM" else "BITGET_POLLED_OR_STREAM_NOT_LIVE", evidence, caveats, evaluatedAtMs)
    }

    fun unavailable(side: String, evaluatedAtMs: Long = System.currentTimeMillis(), reason: String = "Assessment unavailable."): OrderFlowSniperAssessment =
        OrderFlowSniperAssessment(side.trim().uppercase().ifBlank { "UNKNOWN" }, SniperFlowRead.UNAVAILABLE, 50, 0, "unavailable",
            "UNAVAILABLE", emptyList(), listOf(reason, "MTF execution remains unaffected."), evaluatedAtMs)
}
