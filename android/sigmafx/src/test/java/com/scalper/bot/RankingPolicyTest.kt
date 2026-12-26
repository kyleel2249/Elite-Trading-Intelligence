package com.scalper.bot

import com.scalper.bot.trading.RankingPolicy
import com.scalper.bot.trading.RankingPolicy.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RankingPolicyTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test fun onlyRetestStrategyIdsAreRanked() {
        assertEquals(RankingPolicy.RETEST_STRATEGY, RankingPolicy.rankedStrategy("FOREX:MTF_BREAK_RETEST"))
        assertNull(RankingPolicy.rankedStrategy("FXBR:EURUSDUSDT"))
        assertNull(RankingPolicy.rankedStrategy("momentum-v1"))
        assertNull(RankingPolicy.rankedStrategy(null))
    }

    @Test fun noRankingYetDoesNotBlock() {
        assertNull(RankingPolicy.decide(Snapshot(true, 0L, emptySet()), "GBPUSDUSDT", now))
    }

    @Test fun rankingsAreAdvisoryAndDoNotBenchUnrankedSymbols() {
        val s = Snapshot(false, now - day, setOf("EURUSDUSDT"))
        assertNull(RankingPolicy.decide(s, "eurusdusdt", now))
        assertNull(RankingPolicy.decide(s, "GBPUSDUSDT", now))
    }

    @Test fun staleOrUnconfirmedRankingNeverHoldsLiveOrders() {
        assertNull(RankingPolicy.decide(Snapshot(false, now - 15 * day, setOf("EURUSDUSDT")), "EURUSDUSDT", now))
        assertNull(RankingPolicy.decide(null, "EURUSDUSDT", now))
    }
}
