package com.scalper.bot.desk

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.CandleHistory
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.TradingDept
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlinx.coroutines.NonCancellable

data class RegimeStamp(val atMs: Long, val regime: MarketRegime)

data class ReplayState(val running: Boolean = false, val summary: ReplaySummary? = null, val error: String? = null)

/** What the Home panel and the Desk tab show. Rebuilt after every desk pass. */
data class DeskView(
    val status: String = "Starting",
    val updatedMs: Long = 0L,
    val scans: List<DeskScan> = emptyList(),
    val board: List<RankedAgent> = emptyList(),
    val departments: List<DepartmentPerformance> = emptyList(),
    val events: List<DeskEvent> = emptyList(),
    val investigations: Map<String, FailureInvestigation> = emptyMap(),
    val openTrades: Int = 0,
    val nextResearchMs: Long = 0L,
    /** Capital weight per agent used to size live trades (0 for anything that is not ACTIVE). */
    val allocations: Map<String, Double> = emptyMap(),
    /** Cumulative verified net percent per agent, oldest first. */
    val curves: Map<String, List<Double>> = emptyMap(),
    /** Most recent closed forward trades, newest first. */
    val journal: List<Outcome> = emptyList(),   // every verified closed forward trade, newest first
    val regimeTimeline: Map<String, List<RegimeStamp>> = emptyMap(),
    /** Symbols the desk refused to use this pass, with the reason. */
    val quality: Map<String, String> = emptyMap(),
    val fills: Map<String, FillQuote> = emptyMap(),
    val replay: ReplayState = ReplayState(),
    val cloud: String = "Cloud backup: not signed in",
    val lastAdvice: String = "No live trade has asked the desk yet"
)

/**
 * Runs the trading desk in the background on real Bitget candles: reads the regime, collects agent signals, forward forward trades
 * them (see [ShadowBook]), judges the agents on those verified results, and re-researches agents that are unproven or
 * suspended. Read-only market data; it never places an order, so it cannot affect Live execution or their risk limits.
 * State survives restarts in the app's private files directory.
 */
object DeskRuntime {
    val SYMBOLS: List<String> get() = TradingDept.allPairs

    /** Which departments' agents may forward trade a symbol. */
    fun departmentsFor(symbol: String): Set<Department> = buildSet {
        if (symbol in TradingDept.SCALPING.pairs) add(Department.SCALPING)
        if (symbol in TradingDept.DAY.pairs) add(Department.DAY_TRADING)
    }
    private const val BROKER = "Bitget"
    private const val INTERVAL = "5m"
    private const val INTERVAL_MS = 300_000L
    private const val CANDLES = 1000
    /** About three weeks of 5m candles for research, cached on the phone between rounds. */
    private const val RESEARCH_CANDLES = 6000
    private const val PAGE_PAUSE_MS = 120L
    private const val MAX_RESEARCH_SLIPPAGE_PCT = 0.1
    private const val CONTRACTS_URL = "https://api.bitget.com/api/v2/mix/market/contracts?productType=USDT-FUTURES"
    /** Bump when the lab's rules change, so research runs right after the update instead of waiting out the interval. */
    private const val LAB_VERSION = 2
    private const val PASS_MS = 60_000L
    /** Research looks at a fresh window at most this often, so repeated attempts cannot be used to fish for a lucky sealed result. */
    private const val RESEARCH_MS = 6 * 60 * 60_000L
    /** Forward trades are costed as if this many USDT of notional went through the live book. */
    private const val SIM_NOTIONAL_USD = 1_000.0
    private const val CLOUD_PUSH_MS = 15 * 60_000L
    private const val ADVICE_CACHE_MS = 30_000L
    private const val TIMELINE = 48
    private const val TAG = "DeskRuntime"

    var view by mutableStateOf(DeskView())
        private set

    @Volatile private var started = false
    @Volatile private var researchRequested = false
    /** True while the lab holds the desk; callers that must not wait check it first. */
    @Volatile private var researching = false
    @Volatile private var lastResearchMs = 0L
    @Volatile private var lastAdvice = "No live trade has asked the desk yet"
    private var appContext: Context? = null
    private var file: File? = null
    @Volatile private var desk = TradingDesk()
    private var book = ShadowBook()
    private var lastScans = LinkedHashMap<String, DeskScan>()
    private val timeline = LinkedHashMap<String, ArrayList<RegimeStamp>>()
    private var quality = emptyMap<String, String>()
    private var fills = emptyMap<String, FillQuote>()
    private var replayState = ReplayState()
    private var cloudStatus = "Cloud backup: backend not configured"
    private var cloudPulled = false
    private var lastCloudPushMs = 0L
    private var lastCloudScore = -1
    private val adviceCache = HashMap<String, Pair<Long, DeskScan>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        appContext = context.applicationContext
        val dir = File(context.applicationContext.filesDir, "desk")
        file = File(dir, "desk.tsv")
        try {
            val text = file?.takeIf { it.exists() }?.readText()
            // The file holds the desk (agents, outcomes, events) and, after a divider line, the open forward trades.
            val parts = text.orEmpty().split(DIVIDER, limit = 2)
            desk = DeskCodec.decode(parts.getOrNull(0))
            book = ShadowBook.decode(parts.getOrNull(1))
            lastResearchMs = desk.events().lastOrNull { it.kind == "RESEARCH" }?.atMs ?: 0L
        } catch (e: Exception) {
            Log.w(TAG, "Could not read saved desk state; starting fresh", e)
            desk = TradingDesk()
            book = ShadowBook()
        }
        publish("Waiting for the first market pass", 0L)
        val prefs = context.applicationContext.getSharedPreferences("desk_state", Context.MODE_PRIVATE)
        if (prefs.getInt("lab_version", 1) < LAB_VERSION) researchRequested = true
        scope.launch {
            while (isActive) {
                try {
                    pass()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "desk pass failed", e)
                    publish("Pass failed: ${e.message ?: e.javaClass.simpleName}; retrying", System.currentTimeMillis())
                }
                delay(PASS_MS)
            }
        }
    }

    /** Asks for the lab to run on the next pass instead of waiting out the interval. */
    fun requestResearch() {
        researchRequested = true
    }

    /**
     * What the desk thinks of a live trade idea. It can only resize the trade (see [DeskAdvisor]); on any failure, stale or
     * malformed data it returns a neutral vote, so live trading is never blocked or delayed by the desk.
     */
    suspend fun advise(symbol: String, long: Boolean): DeskVote {
        if (researching) return noAdvice(symbol, "research in progress")
        return try {
            val now = System.currentTimeMillis()
            val cached = synchronized(adviceCache) { adviceCache[symbol]?.takeIf { now - it.first < ADVICE_CACHE_MS } }
            val scan = cached?.second ?: run {
                val klines = MarketRepository.klines(symbol, BROKER, INTERVAL, 400)
                if (klines.size < 120) return noAdvice(symbol, "too little candle history")
                val s = Series.from(klines)
                val q = DataQuality.check(s, INTERVAL_MS, now)
                if (!q.ok) return noAdvice(symbol, "data quality: ${q.issues.first()}")
                desk.scan(symbol, s.slice(0, s.size - 1), now, post = false).also { sc -> synchronized(adviceCache) { adviceCache[symbol] = now to sc } }
            }
            val vote = DeskAdvisor.vote(if (long) 1 else -1, scan, desk.allocations())
            lastAdvice = "$symbol ${if (long) "LONG" else "SHORT"}: ${vote.note}; size x${String.format(java.util.Locale.US, "%.2f", vote.sizeFactor)}"
            vote
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "advice unavailable for $symbol", e)
            DeskAdvisor.NEUTRAL
        }
    }

    private fun noAdvice(symbol: String, why: String): DeskVote {
        lastAdvice = "$symbol: desk abstained ($why)"
        return DeskAdvisor.NEUTRAL
    }

    /** Re-runs the desk over saved candles on a copy, so the live desk is untouched. Shown on the Desk tab. */
    fun replay(symbol: String) {
        if (replayState.running || researching) return
        replayState = ReplayState(running = true)
        scope.launch {
            publish(view.status, view.updatedMs)
            replayState = try {
                val klines = MarketRepository.klines(symbol, BROKER, INTERVAL, CANDLES)
                if (klines.size < 400) ReplayState(error = "Only ${klines.size} candles available")
                else {
                    val copy = DeskCodec.decode(DeskCodec.encode(desk))
                    ReplayState(summary = DeskReplay.run(copy, symbol, Series.from(klines), from = 250, quote = fills[symbol]))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ReplayState(error = e.message ?: e.javaClass.simpleName)
            }
            publish(view.status, view.updatedMs)
        }
    }

    private suspend fun fillQuote(symbol: String, funding: Map<String, Double?>): FillQuote? = try {
        val b = MarketRepository.orderBook(symbol, BROKER, 20)
        if (b == null) null else FillModel.fromBook(
            b.bids.map { BookLevel(it.price, it.qty) }, b.asks.map { BookLevel(it.price, it.qty) }, SIM_NOTIONAL_USD, funding[symbol]
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun pass() {
        val now = System.currentTimeMillis()
        val fetched = LinkedHashMap<String, Series>()
        val issues = LinkedHashMap<String, String>()
        for (symbol in SYMBOLS) {
            val klines = MarketRepository.klines(symbol, BROKER, INTERVAL, CANDLES)
            if (klines.size < 60) continue
            val s = Series.from(klines)
            // Bad data would create false outcomes, so a symbol with stale, gapped or malformed candles sits this pass out.
            val q = DataQuality.check(s, INTERVAL_MS, now)
            if (q.ok) fetched[symbol] = s else issues[symbol] = q.issues.joinToString("; ")
        }
        quality = issues
        if (fetched.isEmpty()) {
            publish(if (issues.isEmpty()) "Market data unavailable; retrying" else "Paused: candle data failed quality checks", now)
            return
        }

        val fundingBySymbol: Map<String, Double?> = try {
            MarketRepository.tickers(BROKER).associate { it.symbol to it.fundingRate }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
        val quotes = LinkedHashMap<String, FillQuote>()
        for (symbol in fetched.keys) fillQuote(symbol, fundingBySymbol)?.let { quotes[symbol] = it }
        fills = quotes

        val agentsNow = desk.agents()
        val needsResearch = agentsNow.any { it.status == AgentStatus.UNPROVEN || it.status == AgentStatus.SUSPENDED }
        val hasTrading = agentsNow.any { it.status == AgentStatus.PROBATION || it.status == AgentStatus.ACTIVE }
        val due = researchRequested || now - lastResearchMs >= RESEARCH_MS
        var researchNote = ""
        if (due && (needsResearch || hasTrading)) {
            researchRequested = false
            lastResearchMs = now
            val primarySymbol = fetched.keys.firstOrNull { it == "GBPUSDUSDT" } ?: fetched.keys.first()
            publish("Researching: loading candle history", now)
            val symbols = listOf(primarySymbol) + fetched.keys.filter { it != primarySymbol }.take(3)
            val history = symbols.associateWith { researchSeries(it, fetched.getValue(it), now) }
            val primary = history.getValue(primarySymbol)
            // Other symbols confirm a promotion: an edge that loses money elsewhere on the same market is treated as overfit.
            val confirm = symbols.drop(1).map { history.getValue(it) }
            val costs = researchCosts(symbols, primarySymbol)
            desk.labConfig = desk.labConfig.copy(costs = costs)
            book.feePctPerSide = costs.feePctPerSide
            publish("Researching ${primary.size} candles of $primarySymbol; this can take a few minutes", now)
            researching = true
            try {
                val base = desk.research(primary, now, now, confirm)
                val regimes = desk.researchRegimes(primary, now, now, confirm)
                val ensembles = desk.researchEnsembles(primary, now, now, confirm)
                val demoted = desk.revalidate(primary, now)
                researchNote = "Research on $primarySymbol (${primary.size} candles, fee ${pct(costs.feePctPerSide)} and " +
                    "slippage ${pct(costs.slippagePct)} per side): ${base.size} agent(s) tried, ${base.count { it.promoted }} promoted; " +
                    "${regimes.count { it.promoted }} regime tuning(s) kept of ${regimes.size}; ${ensembles.count { it.promoted }} ensemble(s) of ${ensembles.size}; " +
                    "${demoted.size} demoted by walk-forward check"
            } finally {
                researching = false
            }
            appContext?.getSharedPreferences("desk_state", Context.MODE_PRIVATE)?.edit()?.putInt("lab_version", LAB_VERSION)?.apply()
            desk.logResearch(now, researchNote)
        } else if (due) {
            researchRequested = false
        }

        lastScans = LinkedHashMap()
        for ((symbol, series) in fetched) {
            val r = DeskCycle.step(desk, book, symbol, series, now, departmentsFor(symbol), quotes[symbol]) ?: continue
            lastScans[symbol] = r.scan
            val line = timeline.getOrPut(symbol) { ArrayList() }
            line += RegimeStamp(now, r.scan.regime.regime)
            while (line.size > TIMELINE) line.removeAt(0)
        }
        synchronized(adviceCache) { adviceCache.clear() }
        // Every status change made during this pass (research and trade results alike) carries this pass's timestamp.
        val changes = desk.events().filter { it.atMs == now && it.kind in ANNOUNCED }
        changes.forEach {
            AgentActivityBus.operation("DESK", "DESK ${it.kind}", "${it.agentId}: ${it.detail}")
            if (it.kind != "REGIME_PARAMS") appContext?.let { c -> DeskNotifier.send(c, (it.agentId + it.kind).hashCode(), "Desk: ${it.agentId} ${it.kind.lowercase()}", it.detail) }
        }
        save()
        dailyReport(now)
        syncCloud(now)
        publish(researchNote.ifEmpty { "Watching ${fetched.keys.size} symbols on live $INTERVAL candles" }, now)
    }

    /** Long closed-candle history for the lab; the recent window already fetched is used if the download fails or is shorter. */
    private suspend fun researchSeries(symbol: String, recent: Series, now: Long): Series {
        val fallback = recent.slice(0, recent.size - 1)
        return try {
            val history = CandleHistory.load(
                "desk_${symbol}_$INTERVAL", RESEARCH_CANDLES, INTERVAL_MS, now,
                { end -> if (end == null) MarketRepository.klines(symbol, BROKER, INTERVAL, CANDLES) else MarketRepository.klinesBefore(symbol, BROKER, INTERVAL, end) },
                { delay(PAGE_PAUSE_MS) }
            )
            if (history.fresh && history.bars.size > fallback.size) Series.from(history.bars) else fallback
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "history unavailable for $symbol", e)
            fallback
        }
    }

    /**
     * The exchange's published taker fee (the highest among the tested pairs; an account tier may pay less) and the live
     * book's slippage, never below the backtester's default. Falls back to the default fee when the exchange is unreachable.
     */
    private suspend fun researchCosts(symbols: List<String>, primary: String): CostModel {
        val base = CostModel()
        val fees = try {
            val r = ApiClient.getUrl(CONTRACTS_URL)
            if (r.code == 200) DeskCalibration.parseTakerFees(r.body) else emptyMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
        val fee = symbols.mapNotNull { fees[it] }.maxOrNull() ?: base.feePctPerSide
        val slip = (fills[primary]?.slipPct ?: 0.0).coerceIn(base.slippagePct, MAX_RESEARCH_SLIPPAGE_PCT)
        return base.copy(feePctPerSide = fee, slippagePct = slip)
    }

    private fun pct(d: Double) = String.format(java.util.Locale.US, "%.3f%%", d)

    private fun dailyReport(now: Long) {
        val c = appContext ?: return
        try {
            val prefs = c.getSharedPreferences("desk_state", Context.MODE_PRIVATE)
            val day = now / DeskReport.DAY_MS
            val last = prefs.getLong("last_report_day", -1L)
            if (last == -1L) {
                prefs.edit().putLong("last_report_day", day).apply() // first run: start counting, no report for a day that was not watched
                return
            }
            if (day > last) {
                prefs.edit().putLong("last_report_day", day).apply()
                val text = DeskReport.daily(now, desk.leaderboard(), desk.departments(), desk.events(), desk.outcomes())
                DeskNotifier.send(c, 7001, "Trading desk daily report", text)
                AgentActivityBus.operation("DESK", "DESK DAILY REPORT", text.replace('\n', ' '))
            }
        } catch (e: Exception) {
            Log.w(TAG, "daily report failed", e)
        }
    }

    private suspend fun syncCloud(now: Long) {
        if (!DeskCloud.available) {
            cloudStatus = "Cloud backup: backend not configured"
            return
        }
        try {
            if (!cloudPulled) {
                cloudPulled = true
                val remote = DeskCloud.pull()
                val local = DeskCodec.encode(desk)
                if (DeskSync.adoptCloud(local, remote)) {
                    val parts = remote.orEmpty().split(DIVIDER, limit = 2)
                    desk = DeskCodec.decode(parts[0])
                    lastResearchMs = desk.events().lastOrNull { it.kind == "RESEARCH" }?.atMs ?: lastResearchMs
                    cloudStatus = "Cloud backup: restored from the cloud copy"
                    desk.logResearch(now, "Restored desk state from the cloud backup")
                    save()
                    return
                }
            }
            val text = DeskCodec.encode(desk)
            val score = DeskSync.score(text)
            if (now - lastCloudPushMs >= CLOUD_PUSH_MS && score != lastCloudScore) {
                val ok = kotlinx.coroutines.withContext(NonCancellable) { DeskCloud.push(text, now) }
                if (ok) { lastCloudPushMs = now; lastCloudScore = score }
                cloudStatus = if (ok) "Cloud backup: saved" else "Cloud backup: last save failed, will retry"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            cloudStatus = "Cloud backup error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun publish(status: String, now: Long) {
        val agents = desk.agents()
        val outcomes = desk.outcomes()
        view = DeskView(
            status = status,
            updatedMs = now,
            scans = lastScans.values.toList(),
            board = desk.leaderboard(),
            departments = desk.departments(),
            events = desk.events().takeLast(25).reversed(),
            investigations = agents.mapNotNull { a -> desk.investigation(a.id)?.let { a.id to it } }.toMap(),
            openTrades = book.openCount(),
            nextResearchMs = lastResearchMs + RESEARCH_MS,
            allocations = desk.allocations(),
            curves = DeskReport.curves(outcomes, agents),
            journal = outcomes.filter { it.source.verified }.sortedByDescending { it.atMs },
            regimeTimeline = timeline.mapValues { it.value.toList() },
            quality = quality,
            fills = fills,
            replay = replayState,
            cloud = cloudStatus,
            lastAdvice = lastAdvice
        )
    }

    private fun save() {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "desk.tsv.tmp")
            tmp.writeText(DeskCodec.encode(desk) + DIVIDER + "\n" + book.encode())
            if (!tmp.renameTo(f)) {
                f.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not save desk state", e)
        }
    }

    private const val DIVIDER = "\n#SHADOW"
    private val ANNOUNCED = setOf("PROMOTED", "REQUALIFIED", "ACTIVATED", "SUSPENDED", "DEMOTED", "REGIME_PARAMS")
}
