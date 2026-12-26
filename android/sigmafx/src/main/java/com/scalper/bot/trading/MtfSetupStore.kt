package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditRecord
import com.scalper.bot.history.AuditStage
import com.scalper.bot.history.DecisionAudit

/** Keeps the GBPUSD setup lifecycle across restarts, shows it on screen and writes each stage change to the audit. */
object MtfSetupStore {
    const val AGENT = "MTF strategy setup"
    private const val KEY = "track"
    private var prefs: SharedPreferences? = null

    var track by mutableStateOf(MtfTrack())
        private set
    var latest by mutableStateOf<MtfEvidence?>(null)
        private set
    var nextDueMs by mutableStateOf(0L)
        private set

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("mtf_setup", Context.MODE_PRIVATE)
        prefs = p
        p.getString(KEY, null)?.let { track = MtfTrack.fromJson(it); latest = track.tracked }
    }

    @Synchronized
    fun evaluated(symbol: String, mode: String, e: MtfEvidence, nowMs: Long = System.currentTimeMillis()) {
        val step = MtfSetupTracker.advance(track, e, nowMs)
        track = step.track
        latest = e
        nextDueMs = MtfScanSchedule.nextDueMs(e, nowMs)
        save()
        step.transitions.forEach { t ->
            val ended = t.to == MtfStage.FAILED || t.to == MtfStage.EXPIRED
            runCatching {
                DecisionAudit.record(AuditRecord(
                    nowMs, mode.uppercase(java.util.Locale.US), symbol, AGENT, AuditStage.SYSTEM,
                    if (ended) AuditOutcome.REJECTED else AuditOutcome.PASSED,
                    "${t.from?.name ?: "START"} -> ${t.to.name}: ${t.reason}",
                    e.rows().map { AuditCondition(it.first, null, it.second) },
                    stateKey = "${t.setupId}|${t.from}|${t.to}|$nowMs"
                ))
            }
        }
    }

    @Synchronized
    fun unchanged() {
        track = track.copy(unchangedScans = track.unchangedScans + 1)
        // Counted in memory and persisted with the next evaluation, to avoid a disk write every minute.
    }

    private fun save() { prefs?.edit()?.putString(KEY, track.toJson())?.apply() }
}
