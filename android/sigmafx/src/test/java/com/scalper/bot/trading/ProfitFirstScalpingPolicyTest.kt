package com.scalper.bot.trading

import com.scalper.bot.engine.TradableCandidate
import com.scalper.bot.engine.TradeSignalType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfitFirstScalpingPolicyTest {
    private fun candidate(confidence: Int) = TradableCandidate(
        symbol = "BTCUSDT",
        broker = "Bitget",
        marketType = "USDT-PERP",
        price = 50000.0,
        spreadScoreOk = true,
        regimeFavorable = true,
        signal = TradeSignalType.values().first { it.name != "NONE" },
        confidence = confidence,
        fundingOrSwapInfo = ""
    )

    @Test fun candidateRankingRewardsHigherConfidence() {
        assertTrue(
            ProfitFirstScalpingPolicy.candidateScore(candidate(90)) >
                ProfitFirstScalpingPolicy.candidateScore(candidate(60))
        )
    }

    @Test fun policyUsesAggressiveScalpingThresholds() {
        assertEquals(50, ProfitFirstScalpingPolicy.MIN_CANDIDATE_CONFIDENCE)
        assertEquals(50, ProfitFirstScalpingPolicy.MIN_MTF_SCORE)
        assertEquals(1.2, ProfitFirstScalpingPolicy.MIN_REWARD_TO_RISK, 0.0)
    }
}
