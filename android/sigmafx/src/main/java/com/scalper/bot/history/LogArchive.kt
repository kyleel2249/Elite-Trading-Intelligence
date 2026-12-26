package com.scalper.bot.history

import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class LogLine(val atMs: Long, val message: String)

/**
 * Permanent, append-only log history: one file per calendar day, never trimmed or rewritten by the app.
 * Pure Kotlin so it can be tested on the JVM.
 */
class LogArchive(private val dir: File, private val zone: ZoneId = ZoneId.systemDefault()) {
    private val name = Regex("log-(\\d{4}-\\d{2}-\\d{2})\\.tsv")

    @Synchronized
    fun append(message: String, atMs: Long) {
        dir.mkdirs()
        val day = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
        val clean = message.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
        File(dir, "log-$day.tsv").appendText("$atMs\t$clean\n")
    }

    /** Day files, oldest first, optionally limited to [since]..[until] inclusive. */
    private fun dated(since: LocalDate? = null, until: LocalDate? = null): List<Pair<LocalDate, File>> = (dir.listFiles() ?: emptyArray())
        .mapNotNull { f -> name.matchEntire(f.name)?.let { LocalDate.parse(it.groupValues[1]) to f } }
        .filter { (since == null || !it.first.isBefore(since)) && (until == null || !it.first.isAfter(until)) }
        .sortedBy { it.first }

    private fun files(since: LocalDate? = null, until: LocalDate? = null): List<File> = dated(since, until).map { it.second }

    /** Days that have stored lines, oldest first. */
    fun dayList(since: LocalDate? = null, until: LocalDate? = null): List<LocalDate> = dated(since, until).map { it.first }

    private fun parse(line: String): LogLine? {
        val tab = line.indexOf('\t')
        if (tab <= 0) return null
        val at = line.substring(0, tab).toLongOrNull() ?: return null
        return LogLine(at, line.substring(tab + 1))
    }

    /** Streams history oldest first without loading it all into memory. */
    fun <T> read(since: LocalDate? = null, until: LocalDate? = null, block: (Sequence<LogLine>) -> T): T =
        block(files(since, until).asSequence().flatMap { f -> f.readLines().asSequence() }.mapNotNull(::parse))

    /**
     * Lines stamped inside [fromMs]..[toMs], oldest first. Only the day files that can hold them are listed, and each is
     * opened only while the returned sequence is consumed, so the caller decides when (and on which thread) the reading happens.
     */
    fun between(fromMs: Long, toMs: Long): Sequence<LogLine> {
        val since = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate()
        val until = Instant.ofEpochMilli(toMs).atZone(zone).toLocalDate()
        return read(since, until) { seq -> seq.filter { it.atMs in fromMs..toMs } }
    }

    /** Up to [limit] most recent lines, newest first. Only the tail of each file is read. */
    fun recent(limit: Int, maxBytesPerFile: Int = 512 * 1024): List<LogLine> {
        val out = ArrayList<LogLine>()
        for (f in files().asReversed()) {
            if (out.size >= limit) break
            val text = RandomAccessFile(f, "r").use { raf ->
                val start = (raf.length() - maxBytesPerFile).coerceAtLeast(0L)
                raf.seek(start)
                val bytes = ByteArray((raf.length() - start).toInt())
                raf.readFully(bytes)
                val s = String(bytes, Charsets.UTF_8)
                if (start > 0L) s.substringAfter('\n') else s
            }
            text.split('\n').asReversed().asSequence().mapNotNull(::parse).take(limit - out.size).forEach { out += it }
        }
        return out
    }

    fun sizeBytes(): Long = files().sumOf { it.length() }
    fun days(): Int = files().size
}
