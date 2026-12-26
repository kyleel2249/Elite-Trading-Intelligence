package com.scalper.bot

import com.scalper.bot.history.BundleSources
import com.scalper.bot.history.EventType
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.history.LogLine
import com.scalper.bot.history.PdfTextWriter
import com.scalper.bot.history.SessionBundle
import com.scalper.bot.history.SessionReport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.InflaterInputStream

/** Live-only session package: exchange orders and research analytics remain separate. */
class SessionBundleTest {
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    private val eventAt = ms("2026-12-03T12:00:00Z")
    private val activityEvent = JournalEvent(eventAt, EventType.ACTIVITY, "MARKET", "Live order accepted by Bitget")

    @Test fun packageContainsLiveOnlyAccountAndResearchSections() {
        val window = SessionReport.ended(ms("2026-12-03T16:00:00Z"), ms("2026-12-03T17:00:00Z")).single()
        val sources = BundleSources(
            journal = emptyList(), events = listOf(activityEvent), orders = emptyList(),
            desk = emptyList(), departments = emptyList(), openPositions = emptyList(),
            logs = { sequenceOf(LogLine(eventAt - 1000, "before"), LogLine(eventAt + 1000, "after")) }
        )
        val text = SessionBundle.lines(window, window.startMs, ZoneOffset.UTC, sources, ms("2026-12-03T17:05:00Z")).joinToString("\n")
        assertTrue(text.contains("Execution mode: LIVE"))
        assertTrue(text.contains("Live account: results, exchange orders and open positions"))
        assertTrue(text.contains("Desk research journal (hypothetical analysis only)"))
        assertTrue(text.contains("Live order accepted by Bitget"))
    }

    @Test fun aSourceThatFailsLeavesAVisibleNoteAndTheRestOfThePackage() {
        val window = SessionReport.ended(ms("2026-12-03T16:00:00Z"), ms("2026-12-03T17:00:00Z")).single()
        val sources = BundleSources(
            journal = emptyList(), events = emptyList(), orders = emptyList(),
            desk = emptyList(), departments = emptyList(), openPositions = emptyList(),
            logs = { error("disk unavailable") }
        )
        val text = SessionBundle.lines(window, window.startMs, ZoneOffset.UTC, sources, ms("2026-12-03T17:05:00Z")).joinToString("\n")
        assertTrue(text.contains("could not be read completely: disk unavailable"))
        assertTrue(text.contains("END OF SESSION PACKAGE"))
    }

    @Test fun compressedPdfKeepsValidOffsetsAndInflatesToTheText() {
        val out = ByteArrayOutputStream()
        PdfTextWriter.write(out, "T", (1..200).asSequence().map { "row $it" }, compress = true)
        val bytes = out.toByteArray()
        val pdf = String(bytes, Charsets.ISO_8859_1)
        assertTrue(pdf.contains("/Count 3"))
        assertTrue(pdf.contains("/FlateDecode"))
        val xref = pdf.substringAfter("startxref\n").substringBefore("\n").toInt()
        assertTrue(pdf.substring(xref).startsWith("xref"))
        pdf.substring(xref).lines().drop(3).takeWhile { it.endsWith("n ") }.forEachIndexed { i, line ->
            assertTrue(pdf.substring(line.take(10).toInt()).startsWith("${i + 1} 0 obj"))
        }
        val start = pdf.indexOf("stream\n") + "stream\n".length
        val end = pdf.indexOf("\nendstream", start)
        val inflated = InflaterInputStream(ByteArrayInputStream(bytes, start, end - start)).readBytes().toString(Charsets.ISO_8859_1)
        assertTrue(inflated.contains("(row 1) Tj"))
    }

    @Test fun anOrderIsOnlyAcceptedInLiveMode() {
        assertNull(com.scalper.bot.data.ExecutionRepository.accountMismatch("live", "live"))
        assertNotNull(com.scalper.bot.data.ExecutionRepository.accountMismatch("forward", "forward"))
        assertNotNull(com.scalper.bot.data.ExecutionRepository.accountMismatch("live", "forward"))
        assertNotNull(com.scalper.bot.data.ExecutionRepository.accountMismatch("forward", "live"))
    }
}
