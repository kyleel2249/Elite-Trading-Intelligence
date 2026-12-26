package com.scalper.bot.trading

import org.json.JSONArray

/** Parses a weekly economic calendar in the Forex Factory JSON shape: title, country, date (ISO with offset), impact. */
object CalendarFeed {
    const val DEFAULT_URL = "https://nfs.faireconomy.media/ff_calendar_thisweek.json"

    /** High-impact events for [countries], or null when the body is not a calendar. */
    fun parse(body: String, countries: Set<String> = setOf("USD")): List<NewsEvent>? {
        val rows = try { JSONArray(body) } catch (_: Exception) { return null }
        return (0 until rows.length()).mapNotNull { i ->
            val o = rows.optJSONObject(i) ?: return@mapNotNull null
            if (!o.optString("impact").equals("High", true) || o.optString("country").uppercase() !in countries) return@mapNotNull null
            val at = try { java.time.OffsetDateTime.parse(o.optString("date")).toInstant().toEpochMilli() }
                catch (_: java.time.DateTimeException) { return@mapNotNull null }
            NewsEvent(at, "${o.optString("country")} ${o.optString("title")}")
        }
    }
}
