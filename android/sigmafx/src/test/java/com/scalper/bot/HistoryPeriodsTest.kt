package com.scalper.bot

import com.scalper.bot.history.BatchZip
import com.scalper.bot.history.ExportRange
import com.scalper.bot.history.LogArchive
import com.scalper.bot.history.SessionReportNames
import com.scalper.bot.history.ZipPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipInputStream

class HistoryPeriodsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val today = LocalDate.of(2026, 12, 4)
    private fun noon(date: LocalDate) = date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun daysAgo(range: ExportRange) =
        (0L..8L).filter { range.contains(noon(today.minusDays(it)), ZoneOffset.UTC, today) }

    @Test fun periodsCoverTheRightDays() {
        assertEquals(listOf(1L), daysAgo(ExportRange.YESTERDAY))
        assertEquals(listOf(0L), daysAgo(ExportRange.TODAY).filter { it >= 0 })
        assertEquals((0L..6L).toList(), daysAgo(ExportRange.WEEK))
        assertEquals((0L..8L).toList(), daysAgo(ExportRange.ALL))
    }

    @Test fun yesterdayLogsExcludeToday() {
        val logs = LogArchive(tmp.newFolder(), ZoneOffset.UTC)
        (0L..2L).forEach { logs.append("d$it", noon(today.minusDays(it))) }
        val r = ExportRange.YESTERDAY
        assertEquals(listOf("d1"), logs.read(r.fromDate(today), r.toDate(today)) { s -> s.map { it.message }.toList() })
        assertEquals(listOf(today.minusDays(1)), logs.dayList(r.fromDate(today), r.toDate(today)))
    }

    @Test fun batchZipKeepsEveryFileEvenWithRepeatedNames() {
        val out = ByteArrayOutputStream()
        val parts = sequenceOf("one", "two").map { text -> ZipPart("a/trade.txt") { it.write(text.toByteArray()) } }
        assertEquals(2, BatchZip.write(out, parts))
        val zip = ZipInputStream(ByteArrayInputStream(out.toByteArray()))
        val found = generateSequence { zip.nextEntry }.map { it.name to zip.readBytes().decodeToString() }.toList()
        assertEquals(listOf("a/trade.txt" to "one", "a/trade-2.txt" to "two"), found)
    }

    @Test fun sessionReportDateComesFromTheFileName() {
        assertEquals(today, SessionReportNames.date("sigmael-session-New-York_2026-12-04_1700.pdf"))
        assertNull(SessionReportNames.date("other.pdf"))
    }
}
