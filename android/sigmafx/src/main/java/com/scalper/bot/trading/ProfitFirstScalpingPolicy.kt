package com.scalper.bot.trading

import com.scalper.bot.engine.TradableCandidate

/**
 * Profit-first scalping policy. It prioritizes the strongest current opportunities and uses the user's
 * configured capital as the absolute allocation ceiling. It does not promise profitability or remove
 * exchange/price/order-integrity checks.
 */
object ProfitFirstScalpingPolicy {
    const val MIN_CANDIDATE_CONFIDENCE = 50
    const val MIN_MTF_SCORE = 50
    const val MIN_STRATEGY_CONFIDENCE = 50
    const val MIN_REWARD_TO_RISK = 1.2
    const val MAX_STRUCTURAL_STOP_PERCENT = 2.5

    fun candidateScore(candidate: TradableCandidate): Double {
        val signalBonus = if (candidate.signal.name != "NONE") 10.0 else -100.0
        val spreadBonus = if (candidate.spreadScoreOk) 15.0 else -100.0
        val regimeBonus = if (candidate.regimeFavorable) 10.0 else 0.0
        return candidate.confidence.coerceIn(0, 100) + signalBonus + spreadBonus + regimeBonus
    }

    /**
     * Confidence-based sizing uses the selected capital as a hard ceiling.
     * The bot may scale down on weaker setups but never silently exceeds the user's configured amount.
     */
    fun positionCapital(configuredCapitalUsd: Double, confidence: Int): Double {
        if (!configuredCapitalUsd.isFinite() || configuredCapitalUsd <= 0.0) return 0.0
        val confidenceFactor = 0.70 + confidence.coerceIn(0, 100) / 100.0 * 0.30
        return (configuredCapitalUsd * confidenceFactor).coerceAtMost(configuredCapitalUsd)
    }
}
