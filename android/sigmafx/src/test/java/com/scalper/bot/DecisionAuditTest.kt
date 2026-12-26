package com.scalper.bot

import com.scalper.bot.history.AuditClassifier
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditRecord
import com.scalper.bot.history.AuditReport
import com.scalper.bot.history.AuditStage
import com.scalper.bot.history.DecisionAudit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.ZoneId

class DecisionAuditTest {
    @After fun close() = DecisionAudit.reset(null)

    private fun record(outcome: AuditOutcome, reason: String, agent: String = "Risk guard", flow: String? = null,
                       stage: AuditStage = AuditStage.GATE, at: Long = System.currentTimeMillis()) =
        AuditRecord(at, "FORWARD", "BTCUSDT", agent, stage, outcome, reason, listOf(AuditCondition("limit", false, "too big")), flow)

    @Test fun everyRepeatIsCountedAndSurvivesStorage() {
        DecisionAudit.reset(Files.createTempDirectory("audit").toFile())
        val start = System.currentTimeMillis() - 10_000
        repeat(5) { DecisionAudit.record(record(AuditOutcome.REJECTED, "loss ${it + 1}.5 over limit", at = start + it)) }
        val stored = DecisionAudit.between(0L, Long.MAX_VALUE)
        assertEquals(5, stored.sumOf { it.repeats })
        assertEquals(2, stored.size)
        assertEquals("too big", stored.first().conditions.single().detail)
    }

    @Test fun reportSeparatesNoOpportunityRejectionAndFailureAndShowsLifecycle() {
        val text = AuditReport.lines(listOf(
            record(AuditOutcome.NO_OPPORTUNITY, "no cross yet", "FX retest agent", stage = AuditStage.EVALUATION),
            record(AuditOutcome.PASSED, "signal", "Day bot", "f1", AuditStage.SIGNAL),
            record(AuditOutcome.EXECUTED, "order 42 confirmed", "Bitget exchange", "f1", AuditStage.EXCHANGE),
            record(AuditOutcome.REJECTED, "daily loss limit", "Risk guard"),
            record(AuditOutcome.TECHNICAL_FAILURE, "backend unreachable", "Backend execution route")
        ), ZoneId.of("UTC")).joinToString("\n")
        assertTrue(text.contains("Genuine absence of opportunity: 1"))
        assertTrue(text.contains("Risk guard: 1"))
        assertTrue(text.contains("Backend execution route: 1"))
        assertTrue(text.contains("f1  FORWARD BTCUSDT: execution confirmed"))
        assertTrue(text.contains("FAIL limit: too big"))
    }

    @Test fun classifierSeparatesBrokenFromRefused() {
        assertEquals(AuditOutcome.TECHNICAL_FAILURE, AuditClassifier.outcome("Backend unreachable"))
        assertEquals(AuditOutcome.REJECTED, AuditClassifier.outcome("Weekend: new Live orders are closed"))
        assertEquals("Trade council", AuditClassifier.agent("The council has benched this strategy"))
    }
}
