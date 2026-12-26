package com.scalper.bot.trading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class LiveReadinessTest {
    private val londonWednesday = Instant.parse("2026-12-09T09:30:00Z").toEpochMilli()
    private val saturday = Instant.parse("2026-12-12T09:30:00Z").toEpochMilli()
    private val promoted = LivePairStatus(TradingDept.DAY, "GBPUSDUSDT", null)
    private val unpromoted = LivePairStatus(TradingDept.SCALPING, "EURUSDUSDT", "instrument not enabled")

    private fun evaluate(
        nowMs: Long = londonWednesday, accountLive: Boolean = true, serverMode: String? = "live",
        serverBlocker: String? = null, hasKeys: Boolean = true, phoneExecution: Boolean = true,
        autoRunning: Boolean = true, suspension: String? = null,
        pairs: List<LivePairStatus> = listOf(promoted, unpromoted)
    ) = LiveReadiness.evaluate(nowMs, accountLive, autoRunning, serverMode, serverBlocker, hasKeys, phoneExecution, suspension, pairs)

    @Test fun readyWhenEveryCheckPassesAndOnePairIsPromoted() {
        val r = evaluate()
        assertTrue(r.checks.joinToString { "${it.label}=${it.ok}" }, r.ready)
        assertEquals(1, r.eligiblePairs)
    }

    @Test fun legacyPairPromotionDoesNotControlTheMtfStrategyReadiness() {
        val r = evaluate(pairs = listOf(unpromoted))
        assertTrue(r.ready)
        assertEquals(1, r.eligiblePairs)
        assertEquals(listOf(TradingUniverse.ONLY_SYMBOL), r.pairs.map { it.symbol })
        assertTrue(r.headline.contains("GBPUSD Multi-Timeframe Strategy"))
    }

    @Test fun onlyOperationalRequirementsBlockReadiness() {
        listOf(
            evaluate(accountLive = false),
            evaluate(autoRunning = false),
            evaluate(serverMode = "forward"),
            evaluate(serverMode = null),
            evaluate(serverBlocker = "Bitget authentication failed"),
            evaluate(suspension = "unresolved order")
        ).forEach { r ->
            assertFalse(r.ready)
            assertEquals(1, r.checks.count { !it.ok })
        }
        // Phone keys, direct-device execution, weekend/session clocks and strategy promotion are advisory/retired.
        assertTrue(evaluate(hasKeys = false).ready)
        assertTrue(evaluate(nowMs = saturday, phoneExecution = false, pairs = listOf(unpromoted)).ready)
    }

    @Test fun readinessDoesNotTreatThePerpetualAsClosedOnWeekends() {
        assertTrue(evaluate(nowMs = saturday).ready)
    }

    @Test fun protectionTextMatchesTheStopSwitch() {
        val claimsStop = EntryStopPolicy.entryProtection.startsWith("Stop-loss and take-profit")
        assertEquals(EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY, claimsStop)
    }
}
