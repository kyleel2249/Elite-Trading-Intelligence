package com.scalper.bot.accounting

import com.scalper.bot.history.CombinedPdf
import com.scalper.bot.history.PdfSection
import com.scalper.bot.history.PdfTextDocument
import com.scalper.bot.history.PdfTextReader
import com.scalper.bot.history.PdfTextWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class CombinedPdfTest {
    private fun combined(vararg sections: PdfSection): ByteArray = ByteArrayOutputStream().also {
        CombinedPdf.write(it, "TEST", "2026-12-05 10:00:00", sections.toList())
    }.toByteArray()

    private fun pageCount(pdf: ByteArray) = Regex("/Type /Page /Parent").findAll(String(pdf, Charsets.ISO_8859_1)).count()

    @Test fun oneFileHoldsEverySectionInOrderWithAContentsList() {
        val pdf = combined(
            PdfSection("Trade logs") { it.line("log one"); it.line("log two") },
            PdfSection("Trade journal") { it.line("journal (x) \\ one") },
            PdfSection("Hypothesis Ledger") { },
            PdfSection("Desk forward journal") { it.line("desk one") },
            PdfSection("Trade session reports") { it.line("--- London ---"); it.pageBreak(); it.line("--- Asia ---") }
        )
        val text = PdfTextReader.lines(pdf)
        assertTrue(String(pdf, Charsets.ISO_8859_1).startsWith("%PDF-1.4"))
        assertTrue(String(pdf, Charsets.ISO_8859_1).trimEnd().endsWith("%%EOF"))
        val order = listOf("1. TRADE LOGS", "log one", "2. TRADE JOURNAL", "journal (x) \\ one", "3. HYPOTHESIS LEDGER", "(no records in this period)", "4. DESK FORWARD JOURNAL", "desk one", "5. TRADE SESSION REPORTS", "--- London ---", "--- Asia ---")
        var at = -1
        order.forEach { marker ->
            val i = text.indexOfFirst { it == marker }
            assertTrue("$marker present and in order", i > at)
            at = i
        }
        assertTrue(text.contains("  3. Hypothesis Ledger"))
        assertEquals(1, text.count { it == "(no records in this period)" })
        // contents page + five sections, with the session section split by an explicit break
        assertEquals(7, pageCount(pdf))
    }

    @Test fun aLongSectionFlowsOverPagesAndNothingIsLost() {
        val lines = (1..300).map { "row $it" }
        val pdf = combined(PdfSection("Trade logs") { s -> lines.forEach { s.line(it) } })
        val text = PdfTextReader.lines(pdf)
        assertEquals(lines, text.filter { it.startsWith("row ") })
        assertTrue(pageCount(pdf) >= 1 + 300 / PdfTextWriter.LINES_PER_PAGE)
    }

    @Test fun aSessionReportSurvivesBeingReadBackAndMerged() {
        val original = ByteArrayOutputStream().also { out ->
            PdfTextWriter.write(out, "Sigmael Auto Trade London session", sequenceOf("Net (1.5) USDT", "path C:\\x", "trade \u2022 one", ""))
        }.toByteArray()
        val lines = PdfTextReader.lines(original)
        assertEquals(listOf("Net (1.5) USDT", "path C:\\x", "trade * one", ""), lines)
        val merged = combined(PdfSection("Trade session reports") { s -> lines.forEach { s.line(it) } })
        assertTrue(PdfTextReader.lines(merged).containsAll(lines.filter { it.isNotEmpty() }))
    }

    @Test fun existingSingleDocumentOutputIsUnchangedInShape() {
        val out = ByteArrayOutputStream()
        PdfTextWriter.write(out, "T", (1..200).asSequence().map { "row $it (x) \\ \u2022" })
        val s = String(out.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(s.startsWith("%PDF-1.4"))
        assertEquals(3, Regex("/Type /Page /Parent").findAll(s).count())
        assertTrue(s.contains("(T - page 1) Tj T* T*"))
    }

    @Test fun anEmptyDocumentIsStillAValidOnePageFile() {
        val out = ByteArrayOutputStream()
        PdfTextDocument(out, "E").finish()
        assertEquals(1, pageCount(out.toByteArray()))
    }

    @Test fun compressedSessionReportsAreReadAndTheCombinedFileIsCompressed() {
        val body = (1..400).map { "session line $it (x) \\ y" }
        val compressed = ByteArrayOutputStream().also { PdfTextWriter.write(it, "London", body.asSequence(), compress = true) }.toByteArray()
        val plain = ByteArrayOutputStream().also { PdfTextWriter.write(it, "London", body.asSequence()) }.toByteArray()
        assertTrue(compressed.size < plain.size)
        assertTrue(String(compressed, Charsets.ISO_8859_1).contains("/FlateDecode"))
        assertEquals(body, PdfTextReader.lines(compressed))
        assertEquals(body, PdfTextReader.lines(plain))
        val merged = combined(PdfSection("Trade session reports") { s -> PdfTextReader.lines(compressed).forEach { s.line(it) } })
        assertTrue(String(merged, Charsets.ISO_8859_1).contains("/FlateDecode"))
        assertEquals(body, PdfTextReader.lines(merged).filter { it.startsWith("session line") })
    }
}
