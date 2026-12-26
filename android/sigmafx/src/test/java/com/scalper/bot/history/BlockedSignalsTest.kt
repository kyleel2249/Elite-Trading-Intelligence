package com.scalper.bot.history

import org.junit.Assert.assertEquals
import org.junit.Test

class BlockedSignalsTest {
    private fun record(agent: String, reason: String, outcome: AuditOutcome = AuditOutcome.REJECTED, mode: String = "LIVE", repeats: Int = 1) =
        AuditRecord(1L, mode, "SOLUSDT", agent, AuditStage.GATE, outcome, reason, repeats = repeats)

    @Test fun eachBlockIsPutUnderTheCheckThatCausedIt() {
        assertEquals(BlockKind.PERMISSION, BlockedSignals.kind(record("Bitget exchange", "Agent permission: Cipher is switched Off.")))
        assertEquals(BlockKind.SESSION, BlockedSignals.kind(record("Session clock", "Execution window closed before submission")))
        assertEquals(BlockKind.RISK, BlockedSignals.kind(record("Risk guard", "Capital above limit")))
        assertEquals(BlockKind.STRATEGY, BlockedSignals.kind(record("Governance", "No validated strategy")))
        assertEquals(BlockKind.EXCHANGE, BlockedSignals.kind(record("Bitget exchange", "timeout", AuditOutcome.TECHNICAL_FAILURE)))
    }

    @Test fun summaryCountsRepeatsForOneAccountAndPutsNoSetupLast() {
        val groups = BlockedSignals.summarise(listOf(
            record("Scanner", "nothing", AuditOutcome.NO_OPPORTUNITY, repeats = 50),
            record("Risk guard", "too large", repeats = 3),
            record("Risk guard", "too large"),
            record("Risk guard", "forward only", mode = "FORWARD"),
            record("Bitget exchange", "filled", AuditOutcome.EXECUTED)
        ), "live")
        assertEquals(listOf("Risk guard", "Scanner"), groups.map { it.check })
        assertEquals(4, groups.first().count)
    }
}
