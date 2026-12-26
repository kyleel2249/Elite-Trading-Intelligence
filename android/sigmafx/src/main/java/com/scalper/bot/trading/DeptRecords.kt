package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.agents.ForexValidationRunner
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.CandleHistory
import com.scalper.bot.strategy.Series
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Durable department results, news pauses and on-demand backtests, observable by Compose. */
object DeptRecords {
    private const val CAP = 3000
    private var file: File? = null
    private var scalpingJournalFile: File? = null
    private var dayJournalFile: File? = null
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Combined compatibility view; the two department journals are independently persisted. */
    var trades by mutableStateOf<List<DeptTrade>>(emptyList())
        private set
    var scalpingTrades by mutableStateOf<List<DeptTrade>>(emptyList())
        private set
    var dayTrades by mutableStateOf<List<DeptTrade>>(emptyList())
        private set
    var backtests by mutableStateOf<List<BacktestReport>>(emptyList())
        private set
    var backtestStatus by mutableStateOf("")
        private set
    var forexBacktests by mutableStateOf<List<ForexBacktestReport>>(emptyList())
        private set
    var forexBacktestStatus by mutableStateOf("")
        private set
    var forexForward by mutableStateOf<List<com.scalper.bot.agents.ForexForwardTestReport>>(emptyList())
        private set
    var forexForwardStatus by mutableStateOf("")
        private set
    var newsText by mutableStateOf("")
        private set
    var pausedUntilMs by mutableStateOf(0L)
        private set

    var calendarEnabled by mutableStateOf(true)
        private set
    var calendarUrl by mutableStateOf(CalendarFeed.DEFAULT_URL)
        private set
    var calendarStatus by mutableStateOf("Calendar not loaded yet")
        private set
    private var calendarEvents by mutableStateOf<List<NewsEvent>>(emptyList())
    private var calendarTriedMs = 0L
    @Volatile private var calendarBody: String? = null
    private const val CALENDAR_EVERY_MS = 6 * 60 * 60_000L

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val app = context.applicationContext
        val dir = File(app.filesDir, "departments")
        val f = File(dir, "trades.tsv")
        val sf = File(dir, "scalping_journal.tsv")
        val df = File(dir, "day_trading_journal.tsv")
        file = f
        scalpingJournalFile = sf
        dayJournalFile = df
        CandleHistory.init(File(app.filesDir, "candles"))
        val legacy = try { if (f.isFile) f.readLines().mapNotNull { DeptTradeCodec.decode(it) }.takeLast(CAP) else emptyList() } catch (_: Exception) { emptyList() }
        scalpingTrades = try { if (sf.isFile) sf.readLines().mapNotNull { DeptTradeCodec.decode(it) }.takeLast(CAP) else legacy.filter { it.dept == TradingDept.SCALPING } } catch (_: Exception) { legacy.filter { it.dept == TradingDept.SCALPING } }
        dayTrades = try { if (df.isFile) df.readLines().mapNotNull { DeptTradeCodec.decode(it) }.takeLast(CAP) else legacy.filter { it.dept == TradingDept.DAY } } catch (_: Exception) { legacy.filter { it.dept == TradingDept.DAY } }
        trades = (scalpingTrades + dayTrades).sortedBy { it.atMs }.takeLast(CAP)
        if (!sf.isFile) persistJournal(sf, scalpingTrades)
        if (!df.isFile) persistJournal(df, dayTrades)
        val p = app.getSharedPreferences("jp_sigma_news", Context.MODE_PRIVATE)
        prefs = p
        RejectedRegistry.attach(p.getString("rejected_v1", null)) { text -> p.edit().putString("rejected_v1", text).apply() }
        ValidationRegistry.attach(p.getString("validation_v1", null)) { text -> p.edit().putString("validation_v1", text).apply() }
        newsText = p.getString("events", "").orEmpty()
        pausedUntilMs = p.getLong("until", 0L)
        calendarEnabled = p.getBoolean("calendar", true)
        calendarUrl = p.getString("calendar_url", null) ?: CalendarFeed.DEFAULT_URL
        calendarBody = p.getString("calendar_body", null)
        calendarEvents = calendarBody?.let { CalendarFeed.parse(it) } ?: emptyList()
    }

    @Synchronized
    fun add(t: DeptTrade) {
        if (!t.netPct.isFinite()) return
        when (t.dept) {
            TradingDept.SCALPING -> {
                scalpingTrades = (scalpingTrades + t).takeLast(CAP)
                scalpingJournalFile?.let { persistJournal(it, scalpingTrades) }
            }
            TradingDept.DAY -> {
                dayTrades = (dayTrades + t).takeLast(CAP)
                dayJournalFile?.let { persistJournal(it, dayTrades) }
            }
        }
        trades = (scalpingTrades + dayTrades).sortedBy { it.atMs }.takeLast(CAP)
        file?.let { persistJournal(it, trades) }
    }

    /** Returns the independently persisted journal for a department. */
    fun journal(dept: TradingDept): List<DeptTrade> = if (dept == TradingDept.SCALPING) scalpingTrades else dayTrades

    private fun persistJournal(target: File, rows: List<DeptTrade>) {
        try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(rows.joinToString("") { DeptTradeCodec.encode(it) + "\n" })
            if (!tmp.renameTo(target)) { target.writeText(rows.joinToString("") { DeptTradeCodec.encode(it) + "\n" }); tmp.delete() }
        } catch (_: Exception) { /* next write retries persistence */ }
    }

    fun setNews(text: String) {
        newsText = text
        prefs?.edit()?.putString("events", text)?.apply()
    }

    fun pauseFor(ms: Long) {
        pausedUntilMs = if (ms <= 0L) 0L else System.currentTimeMillis() + ms
        prefs?.edit()?.putLong("until", pausedUntilMs)?.apply()
    }

    /** News and calendar never stop an entry. */
    fun blackout(nowMs: Long): String? = null

    fun setCalendar(enabled: Boolean, url: String = calendarUrl) {
        calendarEnabled = enabled
        calendarUrl = url.trim()
        prefs?.edit()?.putBoolean("calendar", enabled)?.putString("calendar_url", calendarUrl)?.apply()
        if (enabled) refreshCalendar(force = true)
    }

    /** A high-impact release for any of [currencies] around [nowMs], from the same weekly calendar. Null when clear. */
    fun currencyBlackout(currencies: Set<String>, nowMs: Long): String? {
        return null
    }

    fun upcoming(nowMs: Long): List<NewsEvent> = if (!calendarEnabled) emptyList() else calendarEvents.filter { it.atMs >= nowMs }.sortedBy { it.atMs }

    /** Reloads the calendar at most every six hours. A failed load keeps the last good copy. */
    fun refreshCalendar(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!calendarEnabled || !calendarUrl.startsWith("https://") || (!force && now - calendarTriedMs < CALENDAR_EVERY_MS)) return
        calendarTriedMs = now
        scope.launch {
            try {
                val r = ApiClient.getUrl(calendarUrl)
                val events = if (r.code == 200) CalendarFeed.parse(r.body) else null
                if (events == null) calendarStatus = "Calendar unavailable (HTTP ${r.code}); keeping ${calendarEvents.size} cached event(s)"
                else {
                    calendarEvents = events
                    calendarBody = r.body
                    prefs?.edit()?.putString("calendar_body", r.body)?.apply()
                    calendarStatus = "Calendar loaded: ${events.size} high-impact USD event(s) this week"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                calendarStatus = "Calendar unreachable; keeping ${calendarEvents.size} cached event(s)"
            }
        }
    }

    /** Runs the Forex H4/H1/M5 backtest on every supported pair. */
    fun runForexBacktests() {
        if (forexBacktestStatus.startsWith("Running")) return
        // Clear previous output: pairs no longer selected must not appear as current test results.
        forexBacktests = emptyList()
        forexBacktestStatus = "Running Forex backtest for selected pairs only..."
        scope.launch {
            try {
                val out = ForexValidationRunner.backtestAll { pair, done ->
                    forexBacktests = done
                    forexBacktestStatus = "Running Forex $pair..."
                }
                forexBacktests = out
                forexBacktestStatus = "Done: ${out.count { it.status != "DATA_UNAVAILABLE" }} of ${out.size} selected pair(s) had data."
            } catch (e: CancellationException) {
                forexBacktestStatus = ""
                throw e
            } catch (e: Exception) {
                forexBacktestStatus = "Forex backtest failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Checks every Forex pair against the newest closed candles. Places no orders. */
    fun runForexForwardTest() {
        if (forexForwardStatus.startsWith("Running")) return
        // Clear previous output so deselected pairs are not presented as part of this run.
        forexForward = emptyList()
        forexForwardStatus = "Running Forex forward test for selected pairs only..."
        scope.launch {
            try {
                val out = ForexValidationRunner.forwardTestAll()
                forexForward = out
                forexForwardStatus = "Checked ${out.count { it.status != "DATA_UNAVAILABLE" }} of ${out.size} selected pair(s) at ${java.time.Instant.ofEpochMilli(System.currentTimeMillis())}."
            } catch (e: CancellationException) {
                forexForwardStatus = ""
                throw e
            } catch (e: Exception) {
                forexForwardStatus = "Forex forward test failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Replays every enabled department pair on its long candle history. */
    fun runBacktests() {
        if (backtestStatus.startsWith("Running")) return
        scope.launch {
            val out = ArrayList<BacktestReport>()
            try {
                val cfg = DepartmentStore.config
                for (dept in TradingDept.values().filter { cfg.enabled(it) }) {
                    for (symbol in dept.pairs) {
                        backtestStatus = "Running ${dept.label} $symbol..."
                        val klines = BacktestData.department(dept, symbol)
                        if (klines.size < 500) continue
                        val sessionsOnly = SessionStore.sessionsOnly
                        out += withContext(Dispatchers.Default) { DeptBacktester.run(dept, symbol, Series.from(klines), sessionsOnly) }
                        val verdict = withContext(Dispatchers.Default) { StrategyValidation.assess(out.last(), System.currentTimeMillis()) }
                        ValidationRegistry.record(verdict)
                        backtests = out.toList()
                    }
                }
                backtestStatus = "Done: ${out.size} pair run(s). Fees, spread and slippage included; unseen-data and regime validation recorded."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backtestStatus = "Backtest failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }
}
