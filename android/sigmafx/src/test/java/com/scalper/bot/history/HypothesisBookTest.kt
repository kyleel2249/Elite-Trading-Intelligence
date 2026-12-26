package com.scalper.bot.history

import com.scalper.bot.agents.AgentCycle
import com.scalper.bot.agents.HypothesisLedger
import com.scalper.bot.agents.Regime
import com.scalper.bot.agents.Research
import com.scalper.bot.trading.Finding
import com.scalper.bot.trading.FindingKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset

class HypothesisBookTest {
    @get:Rule val tmp = TemporaryFolder()
    private val hour = HypothesisBook.REPEAT_MS

    private val spec = AgentCycle.generate(Research(Regime.RANGING, 0.06, 0.0)).first()

    private fun rec(at: Long, fp: String, v: IdeaVerdict, findings: List<Finding> = emptyList()) = IdeaRecord(at, "GBPUSD", fp, v, findings)
    private val thin = listOf(Finding("trades", FindingKind.EVIDENCE_SHORTFALL, 2.0, 20.0, 2, "too few"))
    private val bad = listOf(Finding("profit factor", FindingKind.PERFORMANCE_FAILURE, 0.5, 1.2, 40, "losing"))

    /** The reported defect: an empty session must not read as "0 discarded" beside an all-time 148. */
    @Test fun sessionAndAllTimeCountsAreLabelledAndComeFromOneSource() {
        val all = (1..58).map { rec(10L, "t$it", IdeaVerdict.INSUFFICIENT, thin) } +
            (1..90).map { rec(10L, "f$it", IdeaVerdict.FAILED, bad) }
        val text = Hypotheses.report(all, ZoneOffset.UTC, "THIS SESSION") { it > 1000L }.joinToString("\n")
        val (session, total) = text.split("ALL TIME", limit = 2)
        assertTrue(session.contains("Discarded ideas (insufficient + failed): 0"))
        assertTrue(total.contains("Discarded ideas (insufficient + failed): 148"))
        assertTrue(total.contains("Rejected, insufficient evidence: 58"))
        assertTrue(total.contains("Rejected, demonstrated failure: 90"))
    }

    @Test fun eachEvaluatedIdeaHasExactlyOneOutcome() {
        val all = listOf(
            rec(1, "a", IdeaVerdict.GENERATED), rec(2, "a", IdeaVerdict.INSUFFICIENT, thin), rec(2, "a", IdeaVerdict.OBSERVATION),
            rec(1, "b", IdeaVerdict.GENERATED), rec(3, "b", IdeaVerdict.APPROVED), rec(4, "b", IdeaVerdict.FAILED, bad),
            rec(1, "c", IdeaVerdict.GENERATED)
        )
        val c = IdeaCounts.of(all)
        assertEquals(3, c.generated)
        assertEquals(1, c.awaiting)
        assertEquals(2, c.evaluated)
        assertEquals(1, c.observation)
        assertEquals(1, c.failed)
        assertEquals(1, c.discarded)
        assertEquals(c.discarded, c.discardedFindings.size)
    }

    @Test fun recordsSurviveRestartAndRepeatsCountOnce() {
        val f = tmp.newFile()
        val book = HypothesisBook(f)
        book.add(rec(0, "a", IdeaVerdict.GENERATED))
        book.add(rec(5, "a", IdeaVerdict.GENERATED))
        book.add(rec(10, "a", IdeaVerdict.APPROVED))
        book.add(rec(20, "a", IdeaVerdict.APPROVED))
        book.add(rec(10 + hour, "a", IdeaVerdict.APPROVED))
        f.appendText("not json\n")
        assertEquals(3, HypothesisBook(f).records().size)
    }

    @Test fun ledgerVerdictsIncludingRetestsReachTheReportingBook() {
        val book = HypothesisBook(tmp.newFile())
        val recorder = LearningRecorder(tmp.newFile(), {}, book)
        val ledger = HypothesisLedger()
        ledger.onVerdict = recorder::evaluated
        ledger.record(spec, "GBPUSD", "RANGING", "INCONCLUSIVE", "too few", null, 0, findings = thin)
        ledger.record(spec, "GBPUSD", "RANGING", "GATES", "losing", null, HypothesisLedger.RETEST_AFTER_MS, findings = bad)
        val c = IdeaCounts.of(book.records())
        assertEquals(1, c.failed)
        assertEquals(0, c.insufficient)
    }
}
