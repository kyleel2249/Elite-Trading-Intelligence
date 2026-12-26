package com.scalper.bot.trading

import com.scalper.bot.data.OrderBook
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.max

enum class AmdPhase { ACCUMULATION, MANIPULATION, DISTRIBUTION, TRANSITION, INSUFFICIENT_DATA }

data class SessionAmdAssessment(
    val session: String,
    val phase: AmdPhase,
    val direction: SetupDirection,
    val confidence: Int,
    val asiaHigh: Double?,
    val asiaLow: Double?,
    val liquiditySweep: String?,
    val displacementConfirmed: Boolean,
    val explanation: String
)

/** Session-aware AMD model. Session windows use local exchange-centre time zones, including DST. */
object SessionAmdIntelligence {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val london = ZoneId.of("Europe/London")
    private val newYork = ZoneId.of("America/New_York")
    private val sydney = ZoneId.of("Australia/Sydney")

    fun evaluate(candles: List<MarketCandle>, nowMs: Long = System.currentTimeMillis()): SessionAmdAssessment {
        val bars = candles.filter { it.isValid() }.sortedBy { it.openTime }
        if (bars.size < 30) return SessionAmdAssessment(
            "UNKNOWN", AmdPhase.INSUFFICIENT_DATA, SetupDirection.NEUTRAL, 0, null, null,
            null, false, "At least 30 valid candles are required for session and AMD classification."
        )
        val now = Instant.ofEpochMilli(nowMs)
        val tokyoNow = now.atZone(tokyo)
        val londonNow = now.atZone(london)
        val nyNow = now.atZone(newYork)
        val sydneyNow = now.atZone(sydney)
        val tokyoActive = inWindow(tokyoNow, 9, 18)
        val londonActive = inWindow(londonNow, 8, 17)
        val nyActive = inWindow(nyNow, 8, 17)
        val sydneyActive = inWindow(sydneyNow, 7, 16)
        val sessions = buildList {
            if (sydneyActive) add("SYDNEY")
            if (tokyoActive) add("TOKYO")
            if (londonActive) add("LONDON")
            if (nyActive) add("NEW YORK")
        }
        val session = sessions.joinToString(" + ").ifBlank { "OFF-SESSION" }
        val last = bars.last()
        val asiaDate = tokyoNow.toLocalDate()
        val asiaBars = bars.filter {
            val z = Instant.ofEpochMilli(it.openTime).atZone(tokyo)
            z.toLocalDate() == asiaDate && z.toLocalTime() >= LocalTime.of(9, 0) && z.toLocalTime() < LocalTime.of(15, 0)
        }
        val asiaHigh = asiaBars.maxOfOrNull { it.high }
        val asiaLow = asiaBars.minOfOrNull { it.low }
        val sweptHigh = asiaHigh != null && last.high > asiaHigh && last.close < asiaHigh
        val sweptLow = asiaLow != null && last.low < asiaLow && last.close > asiaLow
        val sweep = when {
            sweptHigh -> "ASIA HIGH SWEPT / REJECTED"
            sweptLow -> "ASIA LOW SWEPT / RECLAIMED"
            else -> null
        }
        val direction = displacementDirection(bars)
        val distribution = direction != SetupDirection.NEUTRAL
        val londonOpening = londonActive && londonNow.toLocalTime() < LocalTime.of(10, 30)
        val nyOpening = nyActive && nyNow.toLocalTime() < LocalTime.of(10, 30)
        val phase = when {
            tokyoActive && !londonActive -> AmdPhase.ACCUMULATION
            (londonOpening || nyOpening) && sweep != null -> AmdPhase.MANIPULATION
            (londonOpening || nyOpening) && !distribution -> AmdPhase.MANIPULATION
            (londonActive || nyActive) && distribution -> AmdPhase.DISTRIBUTION
            (londonActive || nyActive) && sweep != null -> AmdPhase.MANIPULATION
            tokyoActive -> AmdPhase.ACCUMULATION
            else -> AmdPhase.TRANSITION
        }
        val phaseDirection = when {
            phase == AmdPhase.MANIPULATION && sweptLow -> SetupDirection.LONG
            phase == AmdPhase.MANIPULATION && sweptHigh -> SetupDirection.SHORT
            phase == AmdPhase.DISTRIBUTION -> direction
            else -> SetupDirection.NEUTRAL
        }
        val confidence = when {
            phase == AmdPhase.DISTRIBUTION && direction != SetupDirection.NEUTRAL -> 75
            phase == AmdPhase.MANIPULATION && sweep != null -> 70
            phase == AmdPhase.ACCUMULATION && asiaBars.size >= 6 -> 65
            phase == AmdPhase.MANIPULATION -> 40
            else -> 25
        }
        val explanation = when (phase) {
            AmdPhase.ACCUMULATION -> "Asian range is forming; monitor its high and low as liquidity reference levels."
            AmdPhase.MANIPULATION -> sweep ?: "London/New York opening window: wait for a confirmed liquidity raid and reclaim."
            AmdPhase.DISTRIBUTION -> "Directional displacement confirmed after the session transition; monitor continuation and opposing liquidity."
            AmdPhase.TRANSITION -> "No active accumulation, manipulation or distribution condition is confirmed."
            AmdPhase.INSUFFICIENT_DATA -> "Insufficient market history."
        }
        return SessionAmdAssessment(session, phase, phaseDirection, confidence, asiaHigh, asiaLow, sweep, distribution, explanation)
    }

    private fun inWindow(time: ZonedDateTime, startHour: Int, endHour: Int): Boolean {
        val t = time.toLocalTime()
        return t >= LocalTime.of(startHour, 0) && t < LocalTime.of(endHour, 0)
    }

    private fun displacementDirection(bars: List<MarketCandle>): SetupDirection {
        val last = bars.lastOrNull() ?: return SetupDirection.NEUTRAL
        val range = (last.high - last.low).coerceAtLeast(1e-12)
        val bodyRatio = abs(last.close - last.open) / range
        val baseline = bars.dropLast(1).takeLast(20).map { it.volume }.average().coerceAtLeast(1e-12)
        val volumeRatio = last.volume / baseline
        return when {
            bodyRatio >= 0.55 && volumeRatio >= 1.15 && last.close > last.open && (last.high - last.close) / range <= 0.25 -> SetupDirection.LONG
            bodyRatio >= 0.55 && volumeRatio >= 1.15 && last.close < last.open && (last.close - last.low) / range <= 0.25 -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
    }
}

data class OrderBookStrategyAssessment(
    val direction: SetupDirection,
    val imbalancePct: Double,
    val spreadBps: Double?,
    val depthUsd: Double,
    val quality: Int,
    val executable: Boolean,
    val warning: String
)

/** Snapshot order-flow confirmation; imbalance is a vote, not proof of executed absorption or hidden liquidity. */
object OrderBookStrategy {
    fun evaluate(book: OrderBook?, referencePrice: Double? = null): OrderBookStrategyAssessment {
        if (book == null || book.bids.isEmpty() || book.asks.isEmpty()) {
            return OrderBookStrategyAssessment(SetupDirection.NEUTRAL, 0.0, null, 0.0, 0, false, "Two-sided order book unavailable.")
        }
        val bidLevels = book.bids.take(10).filter { it.price.isFinite() && it.qty.isFinite() && it.price > 0 && it.qty > 0 }
        val askLevels = book.asks.take(10).filter { it.price.isFinite() && it.qty.isFinite() && it.price > 0 && it.qty > 0 }
        val bid = bidLevels.maxByOrNull { it.price }
        val ask = askLevels.minByOrNull { it.price }
        if (bid == null || ask == null || ask.price <= bid.price) {
            return OrderBookStrategyAssessment(SetupDirection.NEUTRAL, 0.0, null, 0.0, 0, false, "Invalid or crossed order book.")
        }
        val mid = (bid.price + ask.price) / 2.0
        val spread = (ask.price - bid.price) / mid * 10_000.0
        val bids = bidLevels.sumOf { it.price * it.qty }
        val asks = askLevels.sumOf { it.price * it.qty }
        val depth = bids + asks
        val imbalance = if (depth > 0.0) (bids - asks) / depth * 100.0 else 0.0
        val direction = when {
            imbalance >= 8.0 -> SetupDirection.LONG
            imbalance <= -8.0 -> SetupDirection.SHORT
            else -> SetupDirection.NEUTRAL
        }
        val priceValid = referencePrice == null || (referencePrice.isFinite() && referencePrice > 0.0 && referencePrice in bid.price * 0.98..ask.price * 1.02)
        val quality = (100.0 - spread * 5.0 + kotlin.math.ln(1.0 + depth) * 2.0 + kotlin.math.abs(imbalance) * 0.12).toInt().coerceIn(0, 100)
        val executable = spread <= 25.0 && depth >= 250.0 && priceValid && quality >= 25
        val warning = when {
            !priceValid -> "Reference price is detached from the current book."
            spread > 25.0 -> "Spread is too wide for the current scalping execution."
            depth < 250.0 -> "Insufficient visible top-10 depth."
            !executable -> "Order-book quality is below the minimum execution threshold."
            direction == SetupDirection.NEUTRAL -> "Book is balanced; no directional imbalance vote."
            else -> "Directional top-10 depth imbalance detected; verify against candles and trade flow."
        }
        return OrderBookStrategyAssessment(direction, imbalance, spread, depth, quality, executable, warning)
    }

    /** A strong opposite-side book is a veto; neutral books do not manufacture a direction. */
    fun conflicts(book: OrderBookStrategyAssessment, tradeDirection: SetupDirection): Boolean =
        book.direction != SetupDirection.NEUTRAL && book.direction != tradeDirection && abs(book.imbalancePct) >= 18.0
}
