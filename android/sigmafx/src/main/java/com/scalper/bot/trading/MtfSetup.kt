package com.scalper.bot.trading

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Where the H4/H1/M5 setup stands. This only describes what [ForexMultiTimeframeBreakRetest] found; it never creates,
 * blocks or changes a signal. FAILED and EXPIRED are endings and always carry a reason.
 */
enum class MtfStage(val label: String) {
    DATA_UNAVAILABLE("Data unavailable"),
    H4_NEUTRAL("H4 has no direction"),
    WAITING_BREAKOUT("Waiting for H1 breakout"),
    BREAKOUT_CONFIRMED("Breakout confirmed, waiting for M5 retest"),
    CONFIRMATION_PENDING("Retest seen, confirmation pending"),
    ENTRY_READY("Entry ready"),
    FAILED("Setup failed"),
    EXPIRED("Setup expired");

    val active: Boolean get() = this == BREAKOUT_CONFIRMED || this == CONFIRMATION_PENDING || this == ENTRY_READY
}

private const val HOUR_MS = 3_600_000L
private const val M5_BAR_MS = 300_000L

/** The numbers behind one evaluation. Times are candle OPEN times in UTC; null means not reached or not measurable. */
data class MtfEvidence(
    val stage: MtfStage,
    val reason: String,
    /** +1 bullish, -1 bearish, 0 neutral or unknown. */
    val h4Direction: Int = 0,
    val h4Resistance: Double? = null,
    val h4Support: Double? = null,
    val h1OpenMs: Long? = null,
    val h1Close: Double? = null,
    val h1Atr: Double? = null,
    val breakoutOpenMs: Long? = null,
    val breakoutClose: Double? = null,
    val retestOpenMs: Long? = null,
    val m5OpenMs: Long? = null,
    /** The latest H1 candle traded beyond the zone but did not close beyond it. */
    val wickOnly: Boolean = false
) {
    /** The level a breakout has to close beyond: resistance for a long bias, support for a short one. */
    val zone: Double? get() = if (h4Direction > 0) h4Resistance else if (h4Direction < 0) h4Support else null

    /** Latest H1 close relative to the zone in pips; positive is beyond it in the trade direction. */
    val distancePips: Double? get() {
        val z = zone ?: return null
        val c = h1Close ?: return null
        return (c - z) * h4Direction / PIP
    }

    val distanceAtr: Double? get() {
        val a = h1Atr?.takeIf { it > 0.0 } ?: return null
        return distancePips?.let { it * PIP / a }
    }

    val directionLabel: String get() = if (h4Direction > 0) "BULLISH" else if (h4Direction < 0) "BEARISH" else "NEUTRAL"

    /** Changes when the market condition changes, not when only the clock moves. */
    val stateKey: String get() = "${stage.name}|$h4Direction|${zone?.let(::price) ?: "-"}|${breakoutOpenMs ?: "-"}"

    /** Label/value rows shared by the screen, the audit trail and the reports. */
    fun rows(): List<Pair<String, String>> = listOf(
        "Stage" to stage.label,
        "Why" to reason,
        "H4 direction" to directionLabel,
        "H4 resistance" to (h4Resistance?.let(::price) ?: "not measured"),
        "H4 support" to (h4Support?.let(::price) ?: "not measured"),
        "H1 close" to (h1Close?.let { "${price(it)} (candle ${utc(h1OpenMs)})" } ?: "not measured"),
        "H1 position" to (distancePips?.let { d ->
            val atr = distanceAtr?.let { String.format(Locale.US, ", %.2f H1 ATR", kotlin.math.abs(it)) } ?: ""
            String.format(Locale.US, "%.1f pips %s the breakout level%s%s", kotlin.math.abs(d), if (d > 0) "beyond" else "short of",
                atr, if (wickOnly) "; wick only, no close" else "")
        } ?: "no breakout level while H4 is neutral"),
        "Breakout" to (breakoutOpenMs?.let { "H1 candle ${utc(it)} closed ${breakoutClose?.let(::price) ?: "?"}" }
            ?: "none in the last 8 H1 candles"),
        "M5 retest" to (retestOpenMs?.let { "touched at ${utc(it)}" } ?: if (breakoutOpenMs == null) "not started" else "not touched"),
        "M5 rejection" to when {
            stage == MtfStage.ENTRY_READY -> "confirmed"
            stage == MtfStage.CONFIRMATION_PENDING -> "missing or blocked"
            else -> "not reached"
        }
    )

    fun toJson(): JSONObject = JSONObject()
        .put("stage", stage.name).put("why", reason).put("dir", h4Direction).put("res", h4Resistance).put("sup", h4Support)
        .put("h1t", h1OpenMs).put("h1c", h1Close).put("h1atr", h1Atr).put("bt", breakoutOpenMs).put("bc", breakoutClose)
        .put("rt", retestOpenMs).put("m5t", m5OpenMs).put("wick", wickOnly)

    companion object {
        /** One pip of GBPUSD. */
        const val PIP = 0.0001
        private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm 'UTC'", Locale.US).withZone(ZoneOffset.UTC)
        fun price(v: Double): String = String.format(Locale.US, "%.5f", v)
        fun utc(ms: Long?): String = if (ms == null) "-" else TIME.format(Instant.ofEpochMilli(ms))

        fun fromJson(o: JSONObject): MtfEvidence {
            fun d(k: String) = if (o.has(k)) o.getDouble(k) else null
            fun l(k: String) = if (o.has(k)) o.getLong(k) else null
            return MtfEvidence(MtfStage.valueOf(o.getString("stage")), o.getString("why"), o.optInt("dir"), d("res"), d("sup"),
                l("h1t"), d("h1c"), d("h1atr"), l("bt"), d("bc"), l("rt"), l("m5t"), o.optBoolean("wick"))
        }
    }
}

data class MtfTransition(val atMs: Long, val from: MtfStage?, val to: MtfStage, val reason: String, val setupId: String?)

data class MtfTrack(
    /** The last evaluation that had market data. */
    val tracked: MtfEvidence? = null,
    val trackedAtMs: Long = 0L,
    val setupId: String? = null,
    val lastEnded: MtfTransition? = null,
    val history: List<MtfTransition> = emptyList(),
    val evaluations: Int = 0,
    /** Scans that reused the answer because no candle that could change it had closed. */
    val unchangedScans: Int = 0,
    val setupsSeen: Int = 0
) {
    fun toJson(): String {
        fun t(x: MtfTransition) = JSONObject().put("at", x.atMs).put("from", x.from?.name).put("to", x.to.name)
            .put("why", x.reason).put("id", x.setupId)
        return JSONObject().put("tracked", tracked?.toJson()).put("at", trackedAtMs).put("id", setupId)
            .put("ended", lastEnded?.let(::t)).put("history", JSONArray(history.map(::t)))
            .put("n", evaluations).put("same", unchangedScans).put("setups", setupsSeen).toString()
    }

    companion object {
        fun fromJson(text: String): MtfTrack = try {
            val o = JSONObject(text)
            fun t(x: JSONObject) = MtfTransition(x.getLong("at"), if (x.has("from")) MtfStage.valueOf(x.getString("from")) else null,
                MtfStage.valueOf(x.getString("to")), x.getString("why"), if (x.has("id")) x.getString("id") else null)
            val h = o.optJSONArray("history") ?: JSONArray()
            MtfTrack(o.optJSONObject("tracked")?.let(MtfEvidence::fromJson), o.optLong("at"),
                if (o.has("id")) o.getString("id") else null, o.optJSONObject("ended")?.let(::t),
                (0 until h.length()).map { t(h.getJSONObject(it)) }, o.optInt("n"), o.optInt("same"), o.optInt("setups"))
        } catch (_: Exception) { MtfTrack() }
    }
}

/** Turns successive stateless evaluations into one setup lifecycle. Pure. */
object MtfSetupTracker {
    private const val MAX_HISTORY = 30
    private const val UNOBSERVED_MS = 3 * HOUR_MS

    data class Step(val track: MtfTrack, val transitions: List<MtfTransition>)

    fun advance(track: MtfTrack, e: MtfEvidence, nowMs: Long): Step {
        // A data outage says nothing about the market, so the tracked setup is left as it was.
        if (e.stage == MtfStage.DATA_UNAVAILABLE) return Step(track.copy(evaluations = track.evaluations + 1), emptyList())
        val out = ArrayList<MtfTransition>()
        var prev = track.tracked
        var id = track.setupId
        var seen = track.setupsSeen
        fun end(to: MtfStage, reason: String) {
            out += MtfTransition(nowMs, prev?.stage, to, reason, id)
            id = null
        }
        val before = prev
        if (before != null && before.stage.active) {
            if (nowMs - track.trackedAtMs > UNOBSERVED_MS) {
                end(MtfStage.EXPIRED, "The setup was not evaluated for ${(nowMs - track.trackedAtMs) / HOUR_MS} hours, so it can no longer be acted on")
                prev = null
            } else if (e.stage != MtfStage.FAILED && e.h4Direction != before.h4Direction) {
                end(MtfStage.FAILED, "H4 direction changed from ${before.directionLabel} to ${e.directionLabel}")
                prev = null
            } else if (e.stage == MtfStage.WAITING_BREAKOUT) {
                end(MtfStage.EXPIRED, expiry(before, e))
                prev = null
            } else if (before.stage != MtfStage.BREAKOUT_CONFIRMED && e.stage == MtfStage.BREAKOUT_CONFIRMED) {
                end(MtfStage.EXPIRED, if (e.breakoutOpenMs != before.breakoutOpenMs)
                    "A newer H1 close beyond the zone restarted the retest; the earlier retest no longer counts"
                else "The retest is now older than 12 M5 candles and no rejection confirmed it")
                prev = null
            }
        }
        if (id == null && (e.stage.active || (e.stage == MtfStage.FAILED && prev?.stage != MtfStage.FAILED && out.isEmpty()))) {
            id = "${if (e.h4Direction > 0) "LONG" else "SHORT"}-${e.breakoutOpenMs}"
            seen++
        }
        val repeatedFailure = e.stage == MtfStage.FAILED && prev?.stage == MtfStage.FAILED
        if (e.stage != prev?.stage && !repeatedFailure && !(e.stage == MtfStage.FAILED && out.lastOrNull()?.to == MtfStage.FAILED)) {
            out += MtfTransition(nowMs, prev?.stage, e.stage, e.reason, id)
        }
        if (e.stage == MtfStage.FAILED) id = null
        val ended = out.lastOrNull { it.to == MtfStage.FAILED || it.to == MtfStage.EXPIRED } ?: track.lastEnded
        return Step(
            track.copy(tracked = e, trackedAtMs = nowMs, setupId = id, lastEnded = ended,
                history = (track.history + out).takeLast(MAX_HISTORY), evaluations = track.evaluations + 1, setupsSeen = seen),
            out
        )
    }

    private fun expiry(before: MtfEvidence, now: MtfEvidence): String {
        val oldZone = before.zone
        val newZone = now.zone
        val broke = before.breakoutClose
        return if (oldZone != null && newZone != null && broke != null && (broke - newZone) * now.h4Direction <= 0.0)
            "The H4 zone moved from ${MtfEvidence.price(oldZone)} to ${MtfEvidence.price(newZone)} as newer H4 candles entered " +
                "the 20-candle window, so the earlier breakout no longer clears it"
        else "The breakout is older than 8 H1 candles and no newer H1 close confirmed it"
    }
}

/** When the next closed candle could change the answer. */
object MtfScanSchedule {
    fun nextDueMs(e: MtfEvidence, nowMs: Long): Long = when (e.stage) {
        // Decided from H1/H4 alone: nothing changes until the next H1 candle closes.
        MtfStage.H4_NEUTRAL, MtfStage.WAITING_BREAKOUT, MtfStage.FAILED, MtfStage.EXPIRED ->
            e.h1OpenMs?.let { it + 2 * HOUR_MS } ?: nowMs
        // Following a live breakout on M5: re-read at the next M5 close.
        MtfStage.BREAKOUT_CONFIRMED, MtfStage.CONFIRMATION_PENDING -> e.m5OpenMs?.let { it + 2 * M5_BAR_MS } ?: nowMs
        // Never cached: order handling and missing data are retried on every scan, as before.
        MtfStage.DATA_UNAVAILABLE, MtfStage.ENTRY_READY -> nowMs
    }
}
