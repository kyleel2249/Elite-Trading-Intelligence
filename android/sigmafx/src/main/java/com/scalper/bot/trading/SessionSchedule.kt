package com.scalper.bot.trading

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Sigmael Auto Trade strategy sessions. Together they cover the whole FX week (Sunday 17:00 to Friday 17:00 New York) without gaps:
 * London and New York keep their local business hours, and Asia-Pacific is every other hour of that week (Sydney and Tokyo).
 */
enum class TradingSession(val label: String, val zone: ZoneId, val openHour: Int, val closeHour: Int) {
    /** Opens at the New York close (Sunday to Thursday) and runs to the London open; the hour fields are not its bounds. */
    ASIA("Asia-Pacific", ZoneId.of("Asia/Tokyo"), 9, 18),
    LONDON("London", ZoneId.of("Europe/London"), 8, 17),
    NEW_YORK("New York", ZoneId.of("America/New_York"), 8, 17)
}

data class SessionStatus(val open: List<TradingSession>, val studying: List<TradingSession>) {
    val canTrade: Boolean get() = open.isNotEmpty()
    val label: String
        get() {
            val parts = ArrayList<String>()
            if (open.isNotEmpty()) parts += "Trading: " + open.joinToString(" + ") { it.label }
            if (studying.isNotEmpty()) parts += "Studying for: " + studying.joinToString(" + ") { it.label }
            return parts.joinToString(" | ").ifEmpty { "FX market closed for the weekend" }
        }
}

object SessionSchedule {
    /** Study and opportunity scanning starts this long before a session opens. */
    const val STUDY_LEAD_MS = 60 * 60 * 1000L
    private val ACTIVE_SESSIONS = listOf(TradingSession.ASIA, TradingSession.LONDON, TradingSession.NEW_YORK)
    private val NEW_YORK_ZONE = ZoneId.of("America/New_York")
    private const val WEEK_ROLL_HOUR = 17

    private fun at(s: TradingSession, day: ZonedDateTime, hour: Int): Long =
        day.toLocalDate().atTime(hour, 0).atZone(s.zone).toInstant().toEpochMilli()

    private fun weekend(local: ZonedDateTime) =
        local.dayOfWeek == DayOfWeek.SATURDAY || local.dayOfWeek == DayOfWeek.SUNDAY

    private fun inFxWeek(nowMs: Long): Boolean {
        val t = Instant.ofEpochMilli(nowMs).atZone(NEW_YORK_ZONE)
        return when (t.dayOfWeek) {
            DayOfWeek.SATURDAY -> false
            DayOfWeek.SUNDAY -> t.hour >= WEEK_ROLL_HOUR
            DayOfWeek.FRIDAY -> t.hour < WEEK_ROLL_HOUR
            else -> true
        }
    }

    /** 17:00 New York on [day], when an Asia-Pacific session starts on Sunday to Thursday. */
    private fun asiaStart(day: ZonedDateTime): Long? =
        if (day.dayOfWeek == DayOfWeek.FRIDAY || day.dayOfWeek == DayOfWeek.SATURDAY) null
        else day.toLocalDate().atTime(WEEK_ROLL_HOUR, 0).atZone(NEW_YORK_ZONE).toInstant().toEpochMilli()

    /** When the session running at [nowMs] (or today's, for London and New York) opened. */
    fun openedAt(s: TradingSession, nowMs: Long): Long {
        if (s != TradingSession.ASIA) return at(s, Instant.ofEpochMilli(nowMs).atZone(s.zone), s.openHour)
        var day = Instant.ofEpochMilli(nowMs).atZone(NEW_YORK_ZONE)
        while (true) {
            val start = asiaStart(day)
            if (start != null && start <= nowMs) return start
            day = day.minusDays(1)
        }
    }

    /** Closing time of the session that opened at [openMs]. */
    fun closeOf(s: TradingSession, openMs: Long): Long =
        if (s == TradingSession.ASIA) nextOpen(TradingSession.LONDON, openMs)
        else at(s, Instant.ofEpochMilli(openMs).atZone(s.zone), s.closeHour)

    fun isOpen(s: TradingSession, nowMs: Long): Boolean {
        if (s == TradingSession.ASIA) return inFxWeek(nowMs) &&
            !isOpen(TradingSession.LONDON, nowMs) && !isOpen(TradingSession.NEW_YORK, nowMs)
        val local = Instant.ofEpochMilli(nowMs).atZone(s.zone)
        if (weekend(local)) return false
        return nowMs >= at(s, local, s.openHour) && nowMs < at(s, local, s.closeHour)
    }

    /** Next opening strictly after [nowMs]. */
    fun nextOpen(s: TradingSession, nowMs: Long): Long {
        if (s == TradingSession.ASIA) {
            var day = Instant.ofEpochMilli(nowMs).atZone(NEW_YORK_ZONE)
            while (true) {
                val start = asiaStart(day)
                if (start != null && start > nowMs) return start
                day = day.plusDays(1)
            }
        }
        val local = Instant.ofEpochMilli(nowMs).atZone(s.zone)
        var day = local
        while (weekend(day) || at(s, day, s.openHour) <= nowMs) day = day.plusDays(1)
        return at(s, day, s.openHour)
    }

    fun status(nowMs: Long): SessionStatus = SessionStatus(
        ACTIVE_SESSIONS.filter { isOpen(it, nowMs) },
        ACTIVE_SESSIONS.filter { !isOpen(it, nowMs) && nextOpen(it, nowMs) - nowMs <= STUDY_LEAD_MS }
    )

    /** The next session opening. */
    fun upcoming(nowMs: Long): Pair<TradingSession, Long> =
        ACTIVE_SESSIONS.map { it to nextOpen(it, nowMs) }.minByOrNull { it.second }!!
}
