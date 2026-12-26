package com.scalper.bot.history

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * Minimal streaming PDF writer for plain text reports (A4, Courier). Pages are written as they fill, so long
 * histories do not have to fit in memory.
 */
object PdfTextWriter {
    const val CHARS_PER_LINE = 104
    const val LINES_PER_PAGE = 74

    /** Courier with WinAnsi covers Latin-1; common symbols used in the logs are transliterated. */
    fun sanitize(s: String): String = buildString {
        for (ch in s) {
            when (ch) {
                '\u2022', '\u00B7' -> append('*')
                '\u2013', '\u2014', '\u2212' -> append('-')
                '\u2192' -> append("->")
                '\u2018', '\u2019' -> append('\'')
                '\u201C', '\u201D' -> append('"')
                '\u2026' -> append("...")
                '\u2264' -> append("<=")
                '\u2265' -> append(">=")
                '\t' -> append("    ")
                else -> if (ch.code in 32..126 || ch.code in 160..255) append(ch) else append('?')
            }
        }
    }

    fun wrap(line: String, width: Int = CHARS_PER_LINE): List<String> =
        if (line.length <= width) listOf(line) else line.chunked(width)

    /**
     * [compress] stores every page with Flate, which every PDF reader understands. A complete session package holds the
     * full logs of a session, so it is kept small this way; the default keeps the plain, greppable layout.
     */
    fun write(out: OutputStream, title: String, lines: Sequence<String>, compress: Boolean = false) {
        val doc = PdfTextDocument(out, title, compress)
        for (line in lines) doc.add(line)
        doc.finish()
    }
}

/**
 * A PDF built line by line. Pages are written as they fill, so a long history never has to fit in memory, and
 * [pageBreak] starts a new page so several sections can share one file. Every page carries "title - page N".
 */
class PdfTextDocument(private val out: OutputStream, private val title: String, private val compress: Boolean = false) {
    private var position = 0L
    private val offsets = HashMap<Int, Long>()
    private val pages = ArrayList<Int>()
    private var next = 4
    private val buffer = ArrayList<String>(PdfTextWriter.LINES_PER_PAGE)
    private var finished = false

    private fun raw(s: String) {
        val bytes = s.toByteArray(Charsets.ISO_8859_1)
        out.write(bytes)
        position += bytes.size
    }

    private fun obj(id: Int, body: String) {
        offsets[id] = position
        raw("$id 0 obj\n$body\nendobj\n")
    }

    private fun deflate(data: ByteArray): ByteArray {
        val buffer = ByteArrayOutputStream(data.size / 3 + 64)
        DeflaterOutputStream(buffer).use { it.write(data) }
        return buffer.toByteArray()
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

    init {
        raw("%PDF-1.4\n")
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /WinAnsiEncoding >>")
    }

    private fun page(content: List<String>) {
        val pageId = next++
        val streamId = next++
        pages += pageId
        val body = buildString {
            append("BT /F1 8 Tf 10 TL 36 806 Td\n")
            append("(").append(escape(PdfTextWriter.sanitize("$title - page ${pages.size}").take(PdfTextWriter.CHARS_PER_LINE))).append(") Tj T* T*\n")
            content.forEach { append("(").append(escape(it)).append(") Tj T*\n") }
            append("ET")
        }
        obj(pageId, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents $streamId 0 R >>")
        val bytes = body.toByteArray(Charsets.ISO_8859_1)
        if (compress) {
            val packed = deflate(bytes)
            offsets[streamId] = position
            raw("$streamId 0 obj\n<< /Length ${packed.size} /Filter /FlateDecode >>\nstream\n")
            out.write(packed)
            position += packed.size
            raw("\nendstream\nendobj\n")
        } else {
            obj(streamId, "<< /Length ${bytes.size} >>\nstream\n$body\nendstream")
        }
    }

    private fun flush() {
        page(buffer)
        buffer.clear()
    }

    fun add(line: String) {
        check(!finished) { "The document is already finished" }
        for (part in PdfTextWriter.wrap(PdfTextWriter.sanitize(line))) {
            buffer += part
            if (buffer.size == PdfTextWriter.LINES_PER_PAGE) flush()
        }
    }

    /** Ends the current page, if it has anything on it, so the next line starts a fresh one. */
    fun pageBreak() {
        check(!finished) { "The document is already finished" }
        if (buffer.isNotEmpty()) flush()
    }

    fun finish() {
        if (finished) return
        finished = true
        if (buffer.isNotEmpty() || pages.isEmpty()) flush()
        obj(2, "<< /Type /Pages /Count ${pages.size} /Kids [${pages.joinToString(" ") { "$it 0 R" }}] >>")
        val xref = position
        raw("xref\n0 $next\n0000000000 65535 f \n")
        for (id in 1 until next) raw(offsets.getValue(id).toString().padStart(10, '0') + " 00000 n \n")
        raw("trailer\n<< /Size $next /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }
}

/** Reads back the text of a PDF written by [PdfTextDocument] (the app's own reports). Page headers are dropped. */
object PdfTextReader {
    private const val TEXT_END = ") Tj T*"
    private const val HEADER_END = ") Tj T* T*"

    private fun unescape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { append(s[i + 1]); i += 2 } else { append(c); i++ }
        }
    }

    private val streamStart = "stream\n".toByteArray(Charsets.ISO_8859_1)
    private val streamEnd = "\nendstream".toByteArray(Charsets.ISO_8859_1)

    private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
        outer@ for (i in from..data.size - pattern.size) {
            for (k in pattern.indices) if (data[i + k] != pattern[k]) continue@outer
            return i
        }
        return -1
    }

    /** The content streams of the file, inflated when the page dictionary says they are Flate compressed. */
    private fun streams(pdf: ByteArray): List<String> {
        val out = ArrayList<String>()
        var at = 0
        while (true) {
            val start = indexOf(pdf, streamStart, at)
            if (start < 0) break
            val body = start + streamStart.size
            val end = indexOf(pdf, streamEnd, body)
            if (end < 0) break
            // The dictionary sits on the line just before "stream".
            val dictStart = maxOf(0, start - 120)
            val dict = String(pdf, dictStart, start - dictStart, Charsets.ISO_8859_1).substringAfterLast("obj")
            val raw = pdf.copyOfRange(body, end)
            val bytes = if (dict.contains("FlateDecode")) {
                try { InflaterInputStream(raw.inputStream()).use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
            } else raw
            out += String(bytes, Charsets.ISO_8859_1)
            at = end + streamEnd.size
        }
        return out
    }

    fun lines(pdf: ByteArray): List<String> {
        val out = ArrayList<String>()
        for (stream in streams(pdf)) for (line in stream.lineSequence()) {
            if (!line.startsWith("(") || line.endsWith(HEADER_END) || !line.endsWith(TEXT_END)) continue
            out += unescape(line.substring(1, line.length - TEXT_END.length))
        }
        return out
    }
}

/** Where a section of a combined document writes its lines. */
interface PdfSink {
    fun line(text: String)
    fun pageBreak()
}

class PdfSection(val title: String, val write: (PdfSink) -> Unit)

/** Several sections in one PDF: a contents list, then each section on its own page, with a note when one is empty. */
object CombinedPdf {
    fun write(out: OutputStream, title: String, generated: String, sections: List<PdfSection>, compress: Boolean = true) {
        val doc = PdfTextDocument(out, title, compress)
        val rule = "=".repeat(PdfTextWriter.CHARS_PER_LINE)
        doc.add(title)
        doc.add("Generated $generated")
        doc.add("")
        doc.add("Contents")
        sections.forEachIndexed { i, s -> doc.add("  ${i + 1}. ${s.title}") }
        sections.forEachIndexed { i, s ->
            doc.pageBreak()
            doc.add(rule)
            doc.add("${i + 1}. ${s.title.uppercase()}")
            doc.add(rule)
            doc.add("")
            var lines = 0
            s.write(object : PdfSink {
                override fun line(text: String) { lines++; doc.add(text) }
                override fun pageBreak() = doc.pageBreak()
            })
            if (lines == 0) doc.add("(no records in this period)")
        }
        doc.finish()
    }
}
