package com.scalper.bot.trading

import com.scalper.bot.history.DecisionAudit
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.scalper.bot.AppGraph
import com.scalper.bot.council.CouncilStore
import com.scalper.bot.desk.DeskRuntime
import com.scalper.bot.history.BundleSources
import com.scalper.bot.history.DeskLine
import com.scalper.bot.history.ExportRange
import com.scalper.bot.history.OrderLine
import com.scalper.bot.history.PdfTextWriter
import com.scalper.bot.history.ReportFormat
import com.scalper.bot.history.SessionBundle
import com.scalper.bot.history.SessionReportNames
import com.scalper.bot.history.SessionReport
import com.scalper.bot.history.SessionWindow
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.lab.StrategyLab
import com.scalper.bot.ui.screens.deskLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Writes ONE combined PDF after every trading session ([SessionBundle]: session report, trade journal, order records,
 * hypothesis ledger, desk and department research, activity timeline, the complete log and the Strategy Lab), keeps it on the phone, and announces it with a notification and an in-app pop-up. If Android stopped the
 * app, missed sessions are packaged the next time it runs.
 */
object SessionReportCenter {
    private const val CHECK_MS = 30_000L
    /** Grace period for exchange closes at the bell to be reconciled before the report is written. */
    private const val GRACE_MS = SessionBundle.GRACE_MS
    private const val LOOKBACK_MS = 30L * 24 * 3600 * 1000
    private const val CHANNEL_ID = "session_reports"
    private const val KEEP_REPORTS = 90

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var dir: File? = null
    private var prefs: SharedPreferences? = null

    /** Reports the user has not yet downloaded or dismissed, oldest first. Drives the pop-up. */
    var pending by mutableStateOf<List<String>>(emptyList())
        private set
    /** Every stored report file name, newest first. */
    var reports by mutableStateOf<List<String>>(emptyList())
        private set

    fun file(name: String): File? = dir?.let { File(it, name) }?.takeIf { it.isFile }

    /** Stored report names belonging to a period, newest first. */
    fun reportsIn(range: ExportRange, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): List<String> = reports.filter { name ->
        val date = SessionReportNames.date(name)
        if (date != null) range.containsDate(date, today) else range.contains(file(name)?.lastModified() ?: 0L, zone, today)
    }

    fun title(name: String): String = name.removePrefix("sigmael-session-").removeSuffix(".pdf").replace('_', ' ')

    @Synchronized
    fun start(context: Context) {
        if (dir != null) return
        val app = context.applicationContext
        dir = File(app.filesDir, "reports").apply { mkdirs() }
        val p = app.getSharedPreferences("jp_sigma_reports", Context.MODE_PRIVATE)
        prefs = p
        if (p.getLong("checked", 0L) == 0L) p.edit().putLong("checked", System.currentTimeMillis()).apply()
        refresh()
        pending = p.getString("pending", "").orEmpty().split('\n').filter { it.isNotEmpty() && file(it) != null }
        scope.launch {
            while (isActive) {
                try { check(app) } catch (c: CancellationException) { throw c } catch (e: Exception) { Log.w("SessionReport", "report failed", e) }
                delay(CHECK_MS)
            }
        }
    }

    fun dismiss(name: String) = updatePending(pending - name)

    private fun updatePending(next: List<String>) {
        pending = next
        prefs?.edit()?.putString("pending", next.joinToString("\n"))?.apply()
    }

    private fun refresh() {
        reports = (dir?.listFiles() ?: emptyArray()).filter { it.name.endsWith(".pdf") }.sortedByDescending { it.lastModified() }.map { it.name }
    }

    private suspend fun check(app: Context) {
        val p = prefs ?: return
        val now = System.currentTimeMillis()
        val checked = maxOf(p.getLong("checked", now), now - LOOKBACK_MS)
        for (window in SessionReport.ended(checked, now - GRACE_MS)) {
            val name = write(window, p.getLong("reported_end", window.startMs))
            if (name != null) {
                p.edit().putLong("reported_end", window.endMs).apply()
                withContext(Dispatchers.Main.immediate) {
                    refresh()
                    updatePending((pending - name) + name)
                    AutoTradeController.log("[SESSION REPORT] ${window.session.label} complete session package (one PDF: report, journal, orders, desk, departments, logs, Strategy Lab) is ready to download.")
                }
                notify(app, name)
            }
            p.edit().putLong("checked", window.endMs).apply()
        }
    }

    /**
     * A source that cannot be read must not stop the package: it is logged and replaced by one visible placeholder
     * record, so the PDF itself says which part is incomplete.
     */
    private fun <T> source(label: String, placeholder: (String) -> T, read: () -> List<T>): List<T> = try {
        read()
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        Log.w("SessionReport", "$label could not be read for the session package", e)
        listOf(placeholder("[$label could not be read completely: ${e.message ?: e.javaClass.simpleName}]"))
    }

    /** Returns the stored PDF filename, or null only when report storage is unavailable. */
    private suspend fun write(window: SessionWindow, previousEndMs: Long): String? {
        val folder = dir ?: return null
        val journal = withContext(Dispatchers.Main.immediate) { AppGraph.hub.fullJournal() }
        val open = withContext(Dispatchers.Main.immediate) {
            OrderLedger.openLive().map { "LIVE ${it.symbol} ${it.side} state ${it.state} capital ${it.capitalUsd} x${it.leverage} strategy ${it.strategyId ?: "none"} protection verified=${it.protectionVerified}" }
        }
        // The council sits before the package is written, so its minutes are part of it. A failure never blocks the report.
        val council = try {
            CouncilStore.conveneFor(window)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Log.w("SessionReport", "the trade council could not sit", e)
            listOf("[The trade council could not sit: ${e.message ?: e.javaClass.simpleName}]")
        }
        return withContext(Dispatchers.IO) {
            val zone = ZoneId.systemDefault()
            val from = window.startMs - SessionSchedule.STUDY_LEAD_MS
            val to = window.endMs + GRACE_MS
            val orders = source("Order records", { OrderLine(window.endMs, "", it) }) {
                OrderLedger.history().map {
                    OrderLine(it.createdAt, it.mode.uppercase(Locale.US),
                        "${ReportFormat.time(it.createdAt, zone)}  ${it.mode.uppercase(Locale.US)} ${it.exchange} ${it.symbol} ${it.side} " +
                            "capital=${it.capitalUsd} leverage=${it.leverage} state=${it.state} id=${it.exchangeOrderId ?: it.clientOrderId} ${it.note}")
                }
            }
            val desk = source("Desk research journal", { DeskLine(window.endMs, it) }) {
                DeskRuntime.view.journal.map { DeskLine(it.atMs, deskLine(it, zone)) }
            }
            val departments = source("Department trade records", { DeskLine(window.endMs, it) }) {
                DeptRecords.trades.filter { it.live }.map { t ->
                    DeskLine(t.atMs, String.format(Locale.US, "%s  %s  %s  %s  %+.2f%%  session=%s  inputs=%s",
                        ReportFormat.time(t.atMs, zone), t.dept.label, t.symbol, "LIVE", t.netPct, t.session, t.tags.joinToString("+")))
                }
            }
            // Latest backtest verdicts, market evaluation and forward tests of the Strategy Lab.
            val lab = source("Strategy Lab", { it }) { StrategyLab.reportLines() }
            val sources = BundleSources(
                journal = journal,
                events = TradeHistory.eventsBetween(from, to),
                orders = orders,
                desk = desk,
                departments = departments,
                openPositions = open,
                // Read lazily while the PDF is streamed, so a full session of logs never has to fit in memory.
                logs = { TradeHistory.logsBetween(from, to) },
                council = council,
                audit = DecisionAudit.between(from, to),
                lab = lab,
                hypotheses = com.scalper.bot.history.Hypotheses.records()
            )
            // Emit a package for every completed market session, even when it had zero trades or decisions.
            val day = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm", Locale.US).format(Instant.ofEpochMilli(window.endMs).atZone(zone))
            val name = "sigmael-session-${window.session.label.replace(' ', '-')}_$day.pdf"
            val tmp = File(folder, "$name.tmp")
            try {
                tmp.outputStream().use { out ->
                    PdfTextWriter.write(out, "Sigmael Auto Trade ${window.session.label} session package",
                        SessionBundle.lines(window, previousEndMs, zone, sources), compress = true)
                }
                check(tmp.renameTo(File(folder, name))) { "could not store $name" }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
            (folder.listFiles() ?: emptyArray()).filter { it.name.endsWith(".pdf") }.sortedByDescending { it.lastModified() }
                .drop(KEEP_REPORTS).forEach { it.delete() }
            name
        }
    }

    private fun notify(context: Context, name: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Session reports", NotificationManager.IMPORTANCE_HIGH))
            }
            val open = PendingIntent.getActivity(context, name.hashCode(),
                com.scalper.bot.hostLaunchIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(name.hashCode(), NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Session package ready")
                .setContentText("Tap to download the combined PDF: ${title(name)}")
                .setAutoCancel(true)
                .setContentIntent(open)
                .build())
        } catch (e: Exception) {
            Log.w("SessionReport", "notification not shown", e) // permission denied: the in-app pop-up still appears
        }
    }
}
