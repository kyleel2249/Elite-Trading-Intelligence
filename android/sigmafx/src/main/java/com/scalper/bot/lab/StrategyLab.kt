package com.scalper.bot.lab

import com.scalper.bot.history.TradeHistory
import com.scalper.bot.history.JournalEvent
import com.scalper.bot.history.EventType
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.AppGraph
import com.scalper.bot.data.Kline
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.DeptRecords
import com.scalper.bot.trading.BacktestData
import com.scalper.bot.trading.ForexBacktester
import com.scalper.bot.trading.ForexMultiTimeframeBreakRetest
import com.scalper.bot.trading.DeptBacktester
import com.scalper.bot.trading.DepartmentStore
import com.scalper.bot.trading.ExchangePolicy
import com.scalper.bot.trading.Expectation
import com.scalper.bot.trading.ForexPairStore
import com.scalper.bot.trading.ForwardCheck
import com.scalper.bot.trading.RetestAgent
import com.scalper.bot.trading.SessionStore
import com.scalper.bot.trading.StrategyValidation
import com.scalper.bot.trading.TradingDept
import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.TradingUniverse
import com.scalper.bot.trading.ValidationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt
import java.io.File

/**
 * Backtesting and forward testing for the one enabled strategy: GBPUSD Multi-Timeframe Strategy.
 * Every candle comes from the GBPUSDUSDT Bitget USDT perpetual. Legacy saved pair selections, CFD/spot feeds,
 * indicator-library strategies, learned strategies and generic department strategies do not create lab entries.
 * Backtests and forward tests are manual; automatic scheduling and winner enrollment remain disabled.
 *
 * The H1/M5 replay calls the same closed-candle MTF evaluator used by the live entry path. Performance status
 * (UNPROVEN, PROMISING, VALIDATED or FAILED) is kept separate from market regime. Thin evidence is not labelled
 * as a strategy failure.
 */
object StrategyLab {
    private const val FORWARD_CAP = 500
    private const val MAX_PROBLEMS_SHOWN = 3
    private const val PREFS = "jp_sigma_lab"
    private const val KEY_FORWARD = "forward_v1"
    private const val KEY_AUTO = "auto"
    /** Most under-sampled ideas followed at once. */
    private const val MAX_EVIDENCE_FORWARD = 20
    private const val MAX_DISCARD_LINES = 400
    private const val KEY_AUTO_SET = "auto_set"
    private const val KEY_AUTO_BACKTEST = "auto_backtest"
    private const val KEY_AUTO_WINNERS = "auto_forward_winners"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val forwardMutex = Mutex()
    private var prefs: SharedPreferences? = null
    private var resultsFile: File? = null
    private var runJob: Job? = null
    private val forwardEntries = LinkedHashMap<String, ForwardEntry>()

    var status by mutableStateOf("Ready. Run a backtest to test every strategy on the latest forex market data.")
        private set
    var running by mutableStateOf(false)
        private set
    var progress by mutableStateOf(0f)
        private set
    var results by mutableStateOf<List<LabResult>>(emptyList())
        private set
    var markets by mutableStateOf<List<MarketView>>(emptyList())
        private set
    var lastRunMs by mutableStateOf(0L)
        private set
    var forward by mutableStateOf<List<ForwardView>>(emptyList())
        private set
    var forwardStatus by mutableStateOf("")
        private set
    /** Automatic backtesting and forward-test refresh are intentionally disabled. */
    var forwardAuto by mutableStateOf(false)
        private set
    var autoBacktest by mutableStateOf(false)
        private set
    var autoForwardWinners by mutableStateOf(false)
        private set
    /** Which selected forex pairs the last backtest covered. */
    var coverage by mutableStateOf<ForexCoverage?>(null)
        private set
    var depth by mutableStateOf(LabDepth.QUICK)

    /** The strategy lab is pinned to the single GBPUSDUSDT Bitget perpetual contract. */
    internal fun forexOnly(symbol: String): Boolean = symbol.equals(TradingUniverse.ONLY_SYMBOL, ignoreCase = true)

    /** The only contract the lab may download, test or follow. */
    internal fun selectedForex(symbol: String): Boolean = forexOnly(symbol)

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val app = context.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val file = File(app.filesDir, "lab/results_v1.json")
        resultsFile = file
        val stored = p.getString(KEY_FORWARD, null)?.let { decode(it) }.orEmpty()
        stored.filter { selectedForex(it.target.symbol) && it.target.id == ForexMultiTimeframeBreakRetest.STRATEGY_ID }.forEach { forwardEntries[it.target.key] = it }
        if (stored.size != forwardEntries.size) save() // legacy non-MTF forward tests and non-target instruments are dropped
        publishForward()
        // Force legacy persisted automation preferences off so older installs cannot restart test jobs.
        forwardAuto = false
        autoBacktest = false
        autoForwardWinners = false
        p.edit()
            .putBoolean(KEY_AUTO, false)
            .putBoolean(KEY_AUTO_SET, true)
            .putBoolean(KEY_AUTO_BACKTEST, false)
            .putBoolean(KEY_AUTO_WINNERS, false)
            .apply()
        // Bring back the last backtest without blocking start-up. Only selected pairs are shown; the saved file is untouched.
        scope.launch {
            val saved = withContext(Dispatchers.Default) {
                try { if (file.isFile) LabStore.decode(file.readText()) else null } catch (_: Exception) { null }
            }
            if (saved != null && results.isEmpty() && !running) {
                results = saved.results.filter { selectedForex(it.target.symbol) && it.target.id == ForexMultiTimeframeBreakRetest.STRATEGY_ID }
                markets = emptyList()
                lastRunMs = saved.atMs
                status = "Showing the saved GBPUSD MTF backtest from ${LabReport.time(saved.atMs)}. Run a new one to refresh it."
            }
        }
    }

    // ---- Backtesting -------------------------------------------------------------------------------------------------

    fun runBacktest() {
        if (running) return
        running = true
        progress = 0f
        status = "Starting backtest..."
        runJob = scope.launch {
            try {
                execute()
            } catch (c: CancellationException) {
                status = "Backtest cancelled."
                throw c
            } catch (e: Exception) {
                status = "Backtest failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                running = false
            }
        }
    }

    fun cancel() { runJob?.cancel() }

    /** Retained for compatibility with older UI callers; automatic test scheduling is disabled. */
    fun enableAutoBacktest(on: Boolean) {
        autoBacktest = false
        prefs?.edit()?.putBoolean(KEY_AUTO_BACKTEST, false)?.apply()
    }

    /** Retained for compatibility with older UI callers; automatic winner enrollment is disabled. */
    fun enableAutoForwardWinners(on: Boolean) {
        autoForwardWinners = false
        prefs?.edit()?.putBoolean(KEY_AUTO_WINNERS, false)?.apply()
    }

    /** Every selected forex pair: USDT forex perpetuals first, then the selected Bitget forex CFD pairs. */
    private fun labSymbols(): List<String> = listOf(TradingUniverse.ONLY_SYMBOL)

    /** History for the dedicated strategy: Bitget GBPUSDUSDT USDT perpetual candles only. */
    private suspend fun labHistory(symbol: String, interval: String, bars: Int): List<Kline> =
        if (forexOnly(symbol)) BacktestData.forex(TradingUniverse.ONLY_SYMBOL, interval, bars) else emptyList()

    /** The newest H1/M5 candles for the dedicated strategy, from the same Bitget perpetual source as the backtest. */
    private suspend fun latestCandles(symbol: String, interval: String, limit: Int): List<Kline> {
        if (!selectedForex(symbol)) return emptyList()
        return MarketRepository.klines(TradingUniverse.ONLY_SYMBOL, ExchangePolicy.LABEL, interval, limit)
    }

    private class Batch(val results: List<LabResult>, val market: MarketView?, val silent: List<String>)

    private suspend fun execute() {
        val symbol = TradingUniverse.ONLY_SYMBOL
        val chosen = depth
        status = "Fetching $symbol H1 and M5 Bitget perpetual candles..."
        val h1 = BacktestData.forex(symbol, "1h", ForexBacktester.H1_WINDOW)
        val m5 = BacktestData.forex(symbol, "5m", maxOf(chosen.bars, ForexBacktester.M5_WINDOW))
        if (h1.size < ForexMultiTimeframeBreakRetest.MIN_H4_BARS * 4 ||
            m5.size < ForexBacktester.M5_WINDOW) {
            val reason = "Insufficient Bitget perpetual history for the GBPUSD MTF strategy (H1 ${h1.size}, M5 ${m5.size})."
            results = emptyList()
            markets = emptyList()
            coverage = ForexLabCoverage.build(listOf(symbol), emptySet(), mapOf(symbol to reason))
            status = reason
            progress = 1f
            save()
            return
        }

        status = "Backtesting GBPUSD Multi-Timeframe Strategy on $symbol..."
        val report = withContext(Dispatchers.Default) {
            ForexBacktester.run(symbol, h1, m5, sessionsOnly = true)
        }
        val trades = report.trades.map { trade ->
            LabTrade(
                entryMs = trade.entryAt,
                exitMs = trade.exitAt,
                side = if (trade.side.equals("LONG", true)) 1 else -1,
                netPct = trade.netPct,
                reason = trade.result,
                session = SessionSchedule.status(trade.entryAt).open
                    .joinToString("+") { it.name }
            )
        }
        val target = LabTarget(
            LabKind.DEPARTMENT,
            ForexMultiTimeframeBreakRetest.STRATEGY_ID,
            "GBPUSD Multi-Timeframe Strategy",
            symbol,
            "5m"
        )
        val analysed = LabAnalyzer.analyze(target, trades, m5.size, m5.first().t, m5.last().t)
        val verdict = when (report.status) {
            "VALIDATED" -> LabVerdict.PROFITABLE
            "PROMISING" -> LabVerdict.PROMISING
            "FAILED" -> LabVerdict.REJECTED
            else -> LabVerdict.INSUFFICIENT
        }
        results = listOf(analysed.copy(
            assessment = LabAssessment(
                verdict,
                analysed.assessment.passed,
                analysed.assessment.unmet + report.validationNotes
            ),
            benchmarkPct = LabBenchmark.holdPct(Series.from(m5))
        ))
        markets = emptyList()
        coverage = ForexLabCoverage.build(listOf(symbol), setOf(symbol), emptyMap())
        lastRunMs = System.currentTimeMillis()
        progress = 1f
        status = "$symbol MTF backtest complete: ${report.trades.size} closed trades; ${report.status}; expectancy ${String.format(java.util.Locale.US, "%+.3f", report.expectancyPct)}%."
        save()
        publishForward()
    }

    // ---- Forward testing ---------------------------------------------------------------------------------------------

    /** Starts forward tests for the strategies that passed (or, with [includePromising], also the promising ones). */
    /** A preliminary baseline is for observation only; it never satisfies Live promotion. */
    private fun provisionalExpectation(r: LabResult): Expectation? {
        val values = r.trades.map { it.netPct }
        if (values.isEmpty()) return null
        val mean = values.average()
        val variance = if (values.size > 1) values.sumOf { (it - mean) * (it - mean) } / (values.size - 1) else 0.0
        return Expectation(values.size, mean, values.count { it > 0.0 } * 100.0 / values.size, sqrt(variance))
    }

    fun startForward(includePromising: Boolean) {
        // Only the GBPUSD MTF result can start a forward test.
        val eligible = results.filter { selectedForex(it.target.symbol) }
        val winners = eligible.filter {
            it.assessment.verdict == LabVerdict.PROFITABLE ||
                (includePromising && it.assessment.verdict in setOf(LabVerdict.PROMISING, LabVerdict.INSUFFICIENT))
        }
        // Under-sampled ideas that have not lost money are followed too, so evidence can build. Forward tests place no orders.
        val running = forwardEntries.keys.toSet()
        val gathering = eligible.filter {
            it.assessment.verdict == LabVerdict.INSUFFICIENT && it.metrics.netPct > 0.0 && it.target.key !in running
        }.sortedByDescending { it.metrics.netPct }
            .take((MAX_EVIDENCE_FORWARD - eligible.count { it.assessment.verdict == LabVerdict.INSUFFICIENT && it.target.key in running }).coerceAtLeast(0))
        val wanted = winners + gathering
        if (wanted.isEmpty()) {
            forwardStatus = "Nothing to forward-test yet: run the GBPUSDUSDT strategy backtest first. A strategy must be profitable or promising, or under-sampled without a loss."
            return
        }
        val now = System.currentTimeMillis()
        var added = 0
        var provisional = 0
        for (r in wanted) {
            if (forwardEntries.containsKey(r.target.key)) continue
            val baseline = r.expectation ?: provisionalExpectation(r)
            val isProvisional = r.assessment.verdict == LabVerdict.INSUFFICIENT || r.expectation == null
            forwardEntries[r.target.key] = ForwardEntry(r.target, now, baseline, emptyList(), isProvisional)
            if (isProvisional) provisional++
            added++
        }
        save()
        publishForward()
        forwardStatus = "Forward testing $added new strateg${if (added == 1) "y" else "ies"} from now; $provisional use provisional baselines and are observation-only, ${forwardEntries.size} in total. " +
            "Only candles that arrive after this moment count, and a trade is counted once it has closed. Provisional tests can never establish Live approval."
        refreshForward()
    }

    fun refreshForward() {
        scope.launch {
            try {
                forwardMutex.withLock { refreshForwardNow() }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                forwardStatus = "Forward update failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun stopForward(key: String) {
        forwardEntries.remove(key)
        save()
        publishForward()
    }

    fun clearForward() {
        forwardEntries.clear()
        save()
        publishForward()
        forwardStatus = "All forward tests stopped."
    }

    /** Automatic forward-test refresh is disabled; this setter cannot enable background work. */
    @JvmName("applyForwardAuto")
    fun setForwardAuto(on: Boolean) {
        forwardAuto = false
        prefs?.edit()?.putBoolean(KEY_AUTO, false)?.putBoolean(KEY_AUTO_SET, true)?.apply()
    }

    private suspend fun refreshForwardNow() {
        val all = forwardEntries.values.toList()
        if (all.isEmpty()) { forwardStatus = "No forward tests are running."; return }
        // Forward testing is fixed to GBPUSDUSDT; persisted non-MTF entries were discarded during migration.
        val entries = all.filter { selectedForex(it.target.symbol) }
        val pausedCount = all.size - entries.size
        val pausedNote = if (pausedCount == 0) "" else " $pausedCount paused (pair not selected; trades kept)."
        if (entries.isEmpty()) { forwardStatus = "No forward test is on a selected pair, so nothing was updated.$pausedNote"; return }
        forwardStatus = "Updating ${entries.size} forward test(s) with the newest candles..."
        var newTrades = 0
        val problems = ArrayList<String>()
        val groups = entries.groupBy { Triple(it.target.kind, it.target.symbol, it.target.interval) }
        for ((group, list) in groups) {
            val (kind, symbol, interval) = group
            try {
                val klines = latestCandles(symbol, interval, 1000)
                if (klines.size < 250) {
                    problems += "$symbol $interval: only ${klines.size} candles received"
                    continue
                }
                val h1 = if (kind == LabKind.RETEST || list.any { it.target.id == ForexMultiTimeframeBreakRetest.STRATEGY_ID }) Series.from(latestCandles(symbol, "1h", ForexBacktester.H1_WINDOW)) else null
                val minStart = list.minOf { it.startMs }
                val sessionsOnly = SessionStore.sessionsOnly
                val fresh = withContext(Dispatchers.Default) {
                    val whole = Series.from(klines)
                    freshTrades(kind, whole.slice(0, whole.size - 1), h1, list, minStart, sessionsOnly) { ensureActive() }
                }
                for (e in list) {
                    val computed = fresh[e.target.key]
                    if (computed == null) {
                        // A library strategy that did not vote in this window simply has nothing; the others should always produce a list.
                        if (e.target.kind == LabKind.BOOK || e.target.kind == LabKind.DEPARTMENT) {
                            problems += "${e.target.label} $symbol $interval: strategy not found, no trades can be computed"
                        }
                        continue
                    }
                    val add = computed.filter { it.entryMs >= e.startMs }
                    val known = e.trades.map { it.entryMs }.toHashSet()
                    val added = add.count { it.entryMs !in known }
                    if (added > 0) {
                        val merged = (e.trades + add).distinctBy { it.entryMs }.sortedBy { it.entryMs }.takeLast(FORWARD_CAP)
                        newTrades += added
                        forwardEntries[e.target.key] = e.copy(trades = merged)
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                // One market failing must not stop the others; it is tried again on the next update and shown in the status.
                problems += "$symbol $interval: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        save()
        publishForward()
        val tail = if (problems.isEmpty()) "" else
            " Problems: " + problems.take(MAX_PROBLEMS_SHOWN).joinToString("; ") +
                (if (problems.size > MAX_PROBLEMS_SHOWN) " (+${problems.size - MAX_PROBLEMS_SHOWN} more)" else "") + "."
        forwardStatus = "Updated ${entries.size} forward test(s) at ${LabReport.time(System.currentTimeMillis())}: $newTrades new closed trade(s).$pausedNote$tail"
    }

    private fun toKlines(series: Series): List<Kline> =
        (0 until series.size).map { i ->
            Kline(series.t[i], series.o[i], series.h[i], series.l[i], series.c[i], series.v[i])
        }

    /** Trades each forward strategy would have made, recomputed from the newest candles. */
    private fun freshTrades(
        kind: LabKind, s: Series, h1: Series?, list: List<ForwardEntry>, minStart: Long, sessionsOnly: Boolean, check: () -> Unit
    ): Map<String, List<LabTrade>> {
        val out = HashMap<String, List<LabTrade>>()
        when (kind) {
            LabKind.LIBRARY -> {
                val startIdx = s.t.indexOfFirst { it >= minStart }
                if (startIdx < 0) return out
                val from = maxOf(80, startIdx - 2)
                val votes = LabRunner.librarySignals(s, from, check)
                val atr = Indicators.atr(s.h, s.l, s.c, 14)
                for (e in list) {
                    val arr = votes[e.target.id] ?: continue
                    out[e.target.key] = LabRunner.libraryTrades(s, arr, atr, from, check)
                }
            }
            LabKind.DEPARTMENT -> for (e in list) {
                if (e.target.id == ForexMultiTimeframeBreakRetest.STRATEGY_ID) {
                    val h1Bars = h1 ?: continue
                    val report = ForexBacktester.run(
                        e.target.symbol, toKlines(h1Bars), toKlines(s), sessionsOnly = true
                    )
                    out[e.target.key] = report.trades.map { trade ->
                        LabTrade(
                            entryMs = trade.entryAt,
                            exitMs = trade.exitAt,
                            side = if (trade.side.equals("LONG", true)) 1 else -1,
                            netPct = trade.netPct,
                            reason = trade.result,
                            session = SessionSchedule.status(trade.entryAt).open
                                .joinToString("+") { it.name }
                        )
                    }
                }
            }
            LabKind.RETEST -> if (h1 != null) {
                val trades = LabRunner.retestTrades(s, h1, check)
                for (e in list) out[e.target.key] = trades
            }
            LabKind.BOOK -> for (e in list) {
                val spec = AppGraph.strategyBook.get(e.target.id)?.spec ?: continue
                out[e.target.key] = LabRunner.bookTrades(s, spec)
            }
        }
        return out
    }

    private fun publishForward() {
        forward = forwardEntries.values.sortedBy { it.startMs }.map { ForwardView(it, ForwardCheck.compare(it.expectation, it.trades.map { t -> t.netPct })) }
    }

    /** The lab as text lines for the end-of-session PDF. */
    fun reportLines(): List<String> =
        listOf("Instrument analysed: ${TradingUniverse.ONLY_SYMBOL} (Bitget USDT perpetual)") + listOfNotNull(coverage?.summary()) + LabReport.full(results, markets, forward)

    // ---- Persistence of forward tests --------------------------------------------------------------------------------

    private fun save() {
        try {
            prefs?.edit()?.putString(KEY_FORWARD, encode(forwardEntries.values))?.apply()
        } catch (_: Exception) {
            // A value that cannot be stored must not take the forward test (or the caller) down; the next save tries again.
        }
    }

    /** org.json refuses NaN and infinity, so a statistic that could not be computed is stored as zero. */
    private fun finite(d: Double): Double = if (d.isFinite()) d else 0.0

    private fun encode(list: Collection<ForwardEntry>): String = JSONArray().also { array ->
        list.forEach { e ->
            array.put(JSONObject()
                .put("kind", e.target.kind.name).put("id", e.target.id).put("label", e.target.label)
                .put("symbol", e.target.symbol).put("interval", e.target.interval).put("start", e.startMs)
                .put("expProvisional", e.expectationProvisional)
                .put("exp", e.expectation?.let { JSONObject().put("n", it.trades).put("avg", finite(it.averagePct)).put("win", finite(it.winRatePct)).put("sd", finite(it.stdevPct)) })
                .put("trades", JSONArray().also { rows ->
                    e.trades.forEach { t -> rows.put(JSONArray().put(t.entryMs).put(t.exitMs).put(t.side).put(finite(t.netPct)).put(t.reason)) }
                }))
        }
    }.toString()

    private fun decode(text: String): List<ForwardEntry>? = try {
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { i ->
            try {
                val o = array.getJSONObject(i)
                val target = LabTarget(LabKind.valueOf(o.getString("kind")), o.getString("id"), o.getString("label"), o.getString("symbol"), o.getString("interval"))
                val exp = o.optJSONObject("exp")?.let { Expectation(it.getInt("n"), it.getDouble("avg"), it.getDouble("win"), it.getDouble("sd")) }
                val rows = o.getJSONArray("trades")
                val trades = (0 until rows.length()).map { k ->
                    val r = rows.getJSONArray(k)
                    LabTrade(r.getLong(0), r.getLong(1), r.getInt(2), r.getDouble(3), r.getString(4))
                }
                ForwardEntry(target, o.getLong("start"), exp, trades, o.optBoolean("expProvisional", false))
            } catch (_: Exception) {
                null
            }
        }
    } catch (_: Exception) {
        null
    }
}
