package com.scalper.bot.accounting

import com.scalper.bot.agents.JournalArchive
import com.scalper.bot.agents.TradeReport
import com.scalper.bot.risk.RiskGuard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JournalAmendTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun report(id: String, pnl: Double, mode: String = "LIVE") =
        TradeReport(id, 1000L, "BTCUSDT", "Bitget", "LONG", null, 100.0, 101.0, 1.0, pnl, "EXCHANGE CLOSE", "REAL", emptyList(), null, listOf("note"), mode)

    @Test fun anAmendedReportKeepsItsPlaceAndItsIdAndReplacesTheNumbers() {
        val f = tmp.newFile("journal.jsonl")
        val j = JournalArchive(f)
        j.add(listOf(report("a", 1.0), report("b", 2.0), report("c", 3.0)))
        j.amend(report("b", 1.75).copy(notes = listOf("note", "reconciled")))
        val all = JournalArchive(f).all()
        assertEquals(listOf("a", "b", "c"), all.map { it.id })
        assertEquals(1.75, all[1].pnlUsd, 1e-12)
        assertEquals(listOf("note", "reconciled"), all[1].notes)
        j.add(listOf(report("b", 99.0)))            // an add of a known id never overwrites
        assertEquals(1.75, JournalArchive(f).all()[1].pnlUsd, 1e-12)
        assertEquals(5.75, JournalArchive(f).all().sumOf { it.pnlUsd }, 1e-12)
    }

    @Test fun liveRealizedTodayIsSetNotAdded() {
        val g = RiskGuard()
        g.recordRealized(-4.0)
        g.syncRealizedToday(2.5)
        g.syncRealizedToday(2.5)
        assertEquals(2.5, g.realizedToday(), 1e-12)
    }
}
