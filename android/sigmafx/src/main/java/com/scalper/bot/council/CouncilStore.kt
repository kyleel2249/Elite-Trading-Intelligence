package com.scalper.bot.council

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.AppGraph
import com.scalper.bot.history.SessionBundle
import com.scalper.bot.history.SessionWindow
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.BacktestData
import com.scalper.bot.trading.AutoTradeController
import com.scalper.bot.trading.DepartmentStore
import com.scalper.bot.trading.DeptBacktester
import com.scalper.bot.trading.StrategyValidation
import com.scalper.bot.trading.ValidationRegistry
import com.scalper.bot.trading.DeptRecords
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.OrderLedger
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.SessionStore
import com.scalper.bot.trading.TelegramBridge
import com.scalper.bot.trading.TradingDept
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Convenes the council, keeps its rulings and minutes on the phone, and answers the Live order path. */
object CouncilStore {
    private const val TAG = "TradeCouncil"
    private const val KEEP_MINUTES = 60
    private const val BACKTEST_TIMEOUT_MS = 120_000L
    private const val DAY_MS = 86_400_000L

    private var dir: File? = null
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sitting = Mutex()

    var state by mutableStateOf(CouncilState())
        private set
    var latest by mutableStateOf<List<String>>(emptyList())
        private set
    var status by mutableStateOf("")
        private set
    private var enforceFlag by mutableStateOf(true)

    /** When on, Live orders follow the rulings. */
    var enforce: Boolean
        get() = enforceFlag
        set(v) { enforceFlag = v; prefs?.edit()?.putBoolean("enforce", v)?.apply() }

    @Synchronized
    fun init(context: Context) {
        if (dir != null) return
        val app = context.applicationContext
        val d = File(app.filesDir, "council").apply { mkdirs() }
        dir = d
        val p = app.getSharedPreferences("jp_sigma_council", Context.MODE_PRIVATE)
        prefs = p
        enforceFlag = p.getBoolean("enforce", true)
        state = CouncilCodec.decode(read(File(d, "state.json")))
        latest = read(File(d, "latest.txt"))?.lines() ?: emptyList()
    }

    private fun read(f: File): String? = try { if (f.isFile) f.readText() else null } catch (_: Exception) { null }

    /** Writes through a temporary file so a killed process cannot leave half a state behind. */
    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }

    fun liveRefusal(strategyId: String, symbol: String): String? =
        if (!enforce) null else TradeCouncil.liveRefusal(state, CouncilSubjects.of(strategyId, symbol))

    fun liveCapital(strategyId: String, symbol: String, capitalUsd: Double): Double =
        if (!enforce) capitalUsd else TradeCouncil.liveCapital(state, CouncilSubjects.of(strategyId, symbol), capitalUsd)

    /** The user's override: forgets one ruling; the next sitting judges the full record again. */
    fun lift(subject: String) {
        scope.launch {
            sitting.withLock {
                val next = state.copy(rulings = state.rulings - subject, actions = state.actions.filter { it.key != "bench:$subject" })
                save(next, null)
                AutoTradeController.log("[COUNCIL] Ruling on $subject lifted by the user.")
            }
        }
    }

    private suspend fun save(next: CouncilState, minutes: CouncilMinutes?) {
        withContext(Dispatchers.IO) {
            val d = dir ?: return@withContext
            write(File(d, "state.json"), CouncilCodec.encode(next))
            if (minutes != null) {
                write(File(d, "latest.txt"), minutes.lines.joinToString("\n"))
                write(File(d, "minutes-${minutes.atMs}.txt"), minutes.lines.joinToString("\n"))
                (d.listFiles() ?: emptyArray()).filter { it.name.startsWith("minutes-") }.sortedByDescending { it.name }
                    .drop(KEEP_MINUTES).forEach { it.delete() }
            }
        }
        withContext(Dispatchers.Main.immediate) {
            state = next
            if (minutes != null) latest = minutes.lines
        }
    }

    /** The sitting after a trading session. Returns its minutes; a session already reviewed returns its stored minutes. */
    suspend fun conveneFor(window: SessionWindow): List<String> {
        val to = window.endMs + SessionBundle.GRACE_MS
        val stored = dir?.let { read(File(it, "minutes-$to.txt")) }
        if (stored != null) return stored.lines()
        if (to <= state.reviewedToMs) return listOf("This session was covered by a later council review.")
        val from = state.reviewedToMs.takeIf { it > 0L } ?: (window.startMs - SessionSchedule.STUDY_LEAD_MS)
        return sit("${window.session.label} session", from, to, scheduled = true)
    }

    /** A review on request, covering the last 24 hours. It does not move the scheduled review boundary. */
    fun conveneNow() {
        if (status.isNotEmpty()) return
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                sit("review on request", now - DAY_MS, now, scheduled = false)
            } catch (c: CancellationException) { throw c } catch (e: Exception) {
                Log.w(TAG, "review failed", e)
                withContext(Dispatchers.Main.immediate) { AutoTradeController.log("[COUNCIL] Review failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private suspend fun sit(title: String, from: Long, to: Long, scheduled: Boolean): List<String> = sitting.withLock {
        try {
            setStatus("Collecting trades and decisions...")
            val journal = withContext(Dispatchers.Main.immediate) { AppGraph.hub.fullJournal() }
            val departments = DeptRecords.trades
            val notes = ArrayList<String>()
            val trades = departments.map { CouncilEvidence.fromDepartment(it) } + journal.mapNotNull { CouncilEvidence.fromJournal(it) }
            val decisions = withContext(Dispatchers.IO) {
                OrderLedger.history().filter { it.createdAt in (from + 1)..to }.map { CouncilEvidence.fromOrder(it) } +
                    TradeHistory.eventsBetween(from + 1, to).mapNotNull { CouncilEvidence.fromEvent(it) }
            }
            val backtests = backtests(notes)
            val (next, minutes) = TradeCouncil.convene(CouncilInput(title, from, to, trades, decisions, backtests, notes), state, scheduled)
            save(next, minutes)
            val benched = minutes.rulings.count { it.ruling == Ruling.BENCHED }
            val probation = minutes.rulings.count { it.ruling == Ruling.PROBATION }
            val summary = "Trade council ($title): ${minutes.rulings.size} strategies reviewed, $benched benched, $probation on probation, ${next.actions.size} action item(s)."
            withContext(Dispatchers.Main.immediate) { AutoTradeController.log("[COUNCIL] $summary") }
            TelegramBridge.alert(summary)
            minutes.lines
        } finally {
            setStatus("")
        }
    }

    private suspend fun setStatus(text: String) = withContext(Dispatchers.Main.immediate) { status = text }

    /** One backtest per enabled department pair; a pair whose candles cannot be read is reported, not guessed. */
    private suspend fun backtests(notes: MutableList<String>): List<CouncilBacktest> {
        val out = ArrayList<CouncilBacktest>()
        val config = DepartmentStore.config
        for (dept in TradingDept.values().filter { config.enabled(it) }) {
            for (symbol in dept.pairs) {
                setStatus("Backtesting ${dept.label} $symbol...")
                try {
                    val klines = withTimeoutOrNull(BACKTEST_TIMEOUT_MS) { BacktestData.department(dept, symbol) }
                    if (klines == null || klines.size < 500) {
                        notes += "Backtest skipped for ${dept.label} $symbol: not enough candles."
                        continue
                    }
                    val sessionsOnly = SessionStore.sessionsOnly
                    val report = withContext(Dispatchers.Default) { DeptBacktester.run(dept, symbol, Series.from(klines), sessionsOnly) }
                    ValidationRegistry.record(StrategyValidation.assess(report, System.currentTimeMillis()))
                    out += CouncilBacktest(CouncilSubjects.department(dept, symbol), report.trades.map { it.netPct })
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    notes += "Backtest failed for ${dept.label} $symbol: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
        if (out.any { it.subject.startsWith("DEPT:SCALPING") }) notes += "Scalping backtests have no order book or tape history; treat them as indicative."
        return out
    }
}
