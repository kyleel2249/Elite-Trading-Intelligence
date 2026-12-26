package com.scalper.bot

import com.scalper.bot.agents.JournalArchive
import com.scalper.bot.agents.TradeReport
import com.scalper.bot.history.LogArchive
import com.scalper.bot.history.PdfTextWriter
import com.scalper.bot.history.ReportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

class HistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = 86_400_000L

    private fun report(id: String, pnl: Double) =
        TradeReport(id, 1000L, "BTCUSDT", "Bitget", "LONG", null, 100.0, 101.0, 1.0, pnl, "TP HIT", "REAL", emptyList(), null, listOf("note"))

    @Test fun logsSurviveReopenAndAreNeverTrimmed() {
        val dir = tmp.newFolder()
        val first = LogArchive(dir, ZoneOffset.UTC)
        repeat(1200) { first.append("line $it", day * 10) }
        first.append("next\nday", day * 11)
        val reopened = LogArchive(dir, ZoneOffset.UTC)
        assertEquals(1201, reopened.read { it.count() })
        assertEquals(listOf("next day", "line 1199"), reopened.recent(2).map { it.message })
        assertEquals(1, reopened.read(LocalDate.ofEpochDay(11)) { it.count() })
        assertEquals(2, reopened.days())
    }

    @Test fun journalKeepsEverythingWithoutDuplicates() {
        val f = File(tmp.newFolder(), "j.jsonl")
        val j = JournalArchive(f)
        j.add((1..300).map { report("r$it", 1.0) })
        j.add(listOf(report("r1", 1.0)))
        f.appendText("{broken")
        val reopened = JournalArchive(f)
        reopened.add(listOf(report("after", -1.0)))
        assertEquals(301, reopened.all().size)
    }

    @Test fun journalTextTotalsTrades() {
        val text = ReportFormat.journal(listOf(report("a", 2.0), report("b", -1.0)), emptyList(), ZoneOffset.UTC).joinToString("\n")
        assertTrue(text.contains("LIVE: 2 trades, 1 wins (50.0%), net 1.0000 USDT"))
    }

    @Test fun pdfPaginatesAndHasValidOffsets() {
        val out = ByteArrayOutputStream()
        PdfTextWriter.write(out, "T", (1..200).asSequence().map { "row $it (x) \\ \u2022" })
        val pdf = out.toString("ISO-8859-1")
        assertTrue(pdf.startsWith("%PDF-1.4"))
        assertTrue(pdf.contains("/Count 3"))
        val xref = pdf.substringAfter("startxref\n").substringBefore("\n").toInt()
        assertTrue(pdf.substring(xref).startsWith("xref"))
        pdf.substring(xref).lines().drop(3).takeWhile { it.endsWith("n ") }.forEachIndexed { i, line ->
            assertTrue(pdf.substring(line.take(10).toInt()).startsWith("${i + 1} 0 obj"))
        }
    }
}
