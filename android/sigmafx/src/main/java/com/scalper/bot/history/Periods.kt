package com.scalper.bot.history

import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The periods every history view and download is split into. "7 days" is today plus the six days before it. */
enum class ExportRange(val label: String) {
    YESTERDAY("Yesterday"), TODAY("Today"), WEEK("7 days"), ALL("All");

    /** First calendar day included, or null for no lower bound. */
    fun fromDate(today: LocalDate): LocalDate? = when (this) {
        YESTERDAY -> today.minusDays(1)
        TODAY -> today
        WEEK -> today.minusDays(6)
        ALL -> null
    }

    /** Last calendar day included, or null for no upper bound. */
    fun toDate(today: LocalDate): LocalDate? = if (this == YESTERDAY) today.minusDays(1) else null

    fun containsDate(date: LocalDate, today: LocalDate): Boolean =
        fromDate(today)?.let { !date.isBefore(it) } != false && toDate(today)?.let { !date.isAfter(it) } != false

    fun contains(atMs: Long, zone: ZoneId, today: LocalDate = LocalDate.now(zone)): Boolean =
        this == ALL || containsDate(Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate(), today)
}

/** One record that can be downloaded alone or inside a batch. */
data class ExportItem(val id: String, val title: String, val fileStem: String, val atMs: Long, val lines: () -> Sequence<String>)

/** One file inside a batch download. */
data class ZipPart(val name: String, val write: (OutputStream) -> Unit)

object BatchZip {
    /** Writes every part into one ZIP, one at a time. Repeated names get a number so nothing is overwritten. */
    fun write(out: OutputStream, parts: Sequence<ZipPart>): Int {
        val used = HashSet<String>()
        var count = 0
        val zip = ZipOutputStream(out)
        parts.forEach { part ->
            var name = part.name
            var n = 2
            while (!used.add(name)) name = "${part.name.substringBeforeLast('.')}-${n++}.${part.name.substringAfterLast('.')}"
            zip.putNextEntry(ZipEntry(name))
            part.write(zip)
            zip.closeEntry()
            count++
        }
        zip.finish()
        zip.flush()
        return count
    }

    /** A name that is safe on any filesystem. */
    fun safeName(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-')
}

object SessionReportNames {
    private val dated = Regex("_(\\d{4}-\\d{2}-\\d{2})_\\d{4}\\.pdf$")

    /** The day a stored session report belongs to, read from its file name. */
    fun date(name: String): LocalDate? = dated.find(name)?.let { runCatching { LocalDate.parse(it.groupValues[1]) }.getOrNull() }
}
