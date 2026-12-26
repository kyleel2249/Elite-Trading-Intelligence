package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Advisory interpretation of observable Bitget prints and book changes.
 * This is NOT an execution gate: missing, stale, sampled or conflicting evidence never
 * makes a strategy signal ineligible. It estimates activity; it cannot identify an
 * institution or reveal the full hidden quantity of an iceberg order.
 */
data class InstitutionalFootprintEvidence(
    val name: String,
    /** +1 buyer/passive bid interest, -1 seller/passive offer interest, 0 non-directional. */
    val direction: Int,
    val points: Int,
    val detail: String
)

data class InstitutionalFootprintAssessment(
    val status: String,
    val direction: Int,
    /** Combined evidence strength, not a probability of a profitable trade. */
    val score: Int,
    val confidence: String,
    val evidence: List<InstitutionalFootprintEvidence>,
    val contradictions: List<String>,
    val advisoryOnly: Boolean = true,
    val mayBlockExecution: Boolean = false
) {
    val summary: String get() = when {
        status != "available" -> "Institutional footprint unavailable; strategy execution is unaffected."
        direction > 0 -> "Possible buyer-side institutional footprint (score $score/100); advisory only."
        direction < 0 -> "Possible seller-side institutional footprint (score $score/100); advisory only."
        else -> "Mixed or non-directional institutional footprint (score $score/100); advisory only."
    }
}

object InstitutionalFootprintEngine {
    /** Builds an explainable score from measurements already collected by OrderFlowHub. */
    fun evaluate(snapshot: OrderFlowSnapshot): InstitutionalFootprintAssessment {
        val evidence = mutableListOf<InstitutionalFootprintEvidence>()
        val contradictions = mutableListOf<String>()

        snapshot.absorption?.let { a ->
            if (a.side != 0 && a.score.isFinite() && a.score > 0.0 &&
                a.refillRatio.isFinite() && a.refillRatio >= 1.0 &&
                a.penetrationBps.isFinite() && a.penetrationBps <= 1.0
            ) {
                val points = (25.0 * (a.score / (a.score + 1.0)).coerceIn(0.0, 1.0)).toInt().coerceIn(1, 25)
                evidence += InstitutionalFootprintEvidence(
                    "measured_absorption", a.side, points,
                    "Aggressive volume ${fmt(a.aggressiveVolume)}; refill ${fmt(a.refillRatio)}x at ${fmt(a.price)}; penetration ${fmt(a.penetrationBps)} bps."
                )
            }
        }

        snapshot.depth?.let { d ->
            if (d.updates >= 10 && d.ofiNormalized.isFinite() && d.netLiquidityBias.isFinite()) {
                val direction = d.direction
                val cancelled = d.bidCancelledUsd + d.askCancelledUsd
                val consumed = d.bidConsumedUsd + d.askConsumedUsd
                val added = d.bidAddedUsd + d.askAddedUsd
                if (cancelled.isFinite() && consumed.isFinite() && added.isFinite() &&
                    cancelled >= 100.0 && cancelled >= max(100.0, consumed * 2.0) &&
                    cancelled >= max(100.0, added * 0.75)
                ) {
                    evidence += InstitutionalFootprintEvidence(
                        "displayed_liquidity_cancellation_anomaly", 0, 8,
                        "Cancellations ${fmt(cancelled)} exceed consumed liquidity ${fmt(consumed)} and are elevated versus additions; not proof of spoofing."
                    )
                }
                val replenishment = when {
                    d.bidAddedUsd + d.askCancelledUsd > d.askAddedUsd + d.bidCancelledUsd -> 1
                    d.askAddedUsd + d.bidCancelledUsd > d.bidAddedUsd + d.askCancelledUsd -> -1
                    else -> 0
                }
                val aligned = direction != 0 && (replenishment == 0 || replenishment == direction)
                val points = if (aligned) (20.0 * abs(d.ofiNormalized).coerceIn(0.0, 1.0)).toInt().coerceIn(1, 20) else 0
                if (points > 0) evidence += InstitutionalFootprintEvidence(
                    "depth_pressure_and_replenishment", direction, points,
                    "OFI ${fmt(d.ofiNormalized)}; liquidity bias ${fmt(d.netLiquidityBias)} across ${d.updates} updates."
                )
                else if (direction != 0 && replenishment != 0) contradictions += "Depth pressure conflicts with net liquidity replenishment."
            }
        }

        snapshot.tape?.let { t ->
            val cvdSlope = if (t.complete5m) t.cvdSlope5m else t.cvdSlope
            val cvdDirection = sign(cvdSlope)
            if (cvdDirection != 0 && cvdSlope.isFinite()) {
                val points = (20.0 * abs(cvdSlope).coerceIn(0.0, 1.0)).toInt().coerceIn(1, 20)
                evidence += InstitutionalFootprintEvidence(
                    "aggressor_cvd", cvdDirection, points,
                    "CVD slope ${fmt(t.cvdSlope)}; 5m slope ${fmt(t.cvdSlope5m)}${if (t.complete5m) " (complete)" else " (sampled)"}."
                )
            }

            val aggressionDirection = when {
                t.buyShare >= (if (t.complete1m) 0.60 else 0.65) -> 1
                t.buyShare <= (if (t.complete1m) 0.40 else 0.35) -> -1
                else -> 0
            }
            if (aggressionDirection != 0 && t.prints >= TradeTape.MIN_PRINTS) {
                val strength = abs(t.buyShare - 0.5) * 2.0
                evidence += InstitutionalFootprintEvidence(
                    "aggressor_volume_imbalance", aggressionDirection,
                    (15.0 * strength).toInt().coerceIn(1, 15),
                    "Buy aggressor share ${fmt(t.buyShare * 100.0)}%; ${t.prints} prints; exchange-classified ${fmt(t.exchangeClassifiedShare * 100.0)}%."
                )
            }

            val largeDirection = sign(t.largePrintDelta)
            if (largeDirection != 0) evidence += InstitutionalFootprintEvidence(
                "large_prints", largeDirection, 10, "Largest-decile print delta ${fmt(t.largePrintDelta)}."
            )

            // Aggression without price progress is a possible absorption clue, not independent proof.
            if (abs(t.cvdSlope) >= 0.35 && abs(t.priceChangePct) <= 0.02) {
                evidence += InstitutionalFootprintEvidence(
                    "aggression_without_price_progress", 0, 0,
                    "Strong aggressor delta with only ${fmt(t.priceChangePct)}% price movement; possible passive absorption, retained as context rather than a separate directional vote."
                )
            }
        }

        val directional = evidence.filter { it.direction != 0 }
        val longPoints = directional.filter { it.direction > 0 }.sumOf { it.points }
        val shortPoints = directional.filter { it.direction < 0 }.sumOf { it.points }
        val total = longPoints + shortPoints
        if (longPoints > 0 && shortPoints > 0) contradictions += "Buyer-side and seller-side evidence are both present."
        val direction = when {
            total == 0 -> 0
            longPoints > shortPoints * 1.25 -> 1
            shortPoints > longPoints * 1.25 -> -1
            else -> 0
        }
        val score = min(100, max(longPoints, shortPoints))
        val confidence = when {
            score >= 55 && direction != 0 -> "strong"
            score >= 30 && direction != 0 -> "moderate"
            score > 0 -> "weak_or_mixed"
            else -> "unavailable"
        }
        return InstitutionalFootprintAssessment(
            status = if (evidence.isEmpty()) "unavailable" else "available",
            direction = direction, score = score, confidence = confidence,
            evidence = evidence.toList(), contradictions = contradictions.distinct()
        )
    }

    private fun sign(value: Double): Int = when {
        !value.isFinite() || value == 0.0 -> 0
        value > 0.0 -> 1
        else -> -1
    }

    private fun fmt(value: Double): String = String.format(java.util.Locale.US, "%.2f", value)
}
