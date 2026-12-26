package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** An automated agent is either disabled or allowed to submit real exchange orders. */
enum class AgentSwitch(val label: String) { OFF("Off"), LIVE("Live") }

data class AgentState(
    val switch: AgentSwitch = AgentSwitch.LIVE,
    /** Live loss below the agent's best Live total since it was last restored. */
    val liveDrawdownUsd: Double = 0.0,
    val disabledAfterLoss: Boolean = false
)

/** An accepted order waiting for its close, so the result is credited to the agent that opened it. */
data class AgentTicket(val agent: String, val mode: String, val symbol: String, val side: String, val atMs: Long)

/** The rules, free of Android so they are unit tested. */
class AgentControlBook {
    var lossLimitUsd: Double = 0.0
        private set
    private val states = LinkedHashMap<String, AgentState>()
    private val tickets = ArrayList<AgentTicket>()

    fun state(agent: String): AgentState = states[key(agent)] ?: AgentState()
    fun agents(): Set<String> = states.keys

    fun setSwitch(agent: String, value: AgentSwitch) { states[key(agent)] = state(agent).copy(switch = value) }
    fun setLossLimit(usd: Double) { lossLimitUsd = if (usd.isFinite() && usd > 0.0) usd else 0.0 }
    fun restore(agent: String) {
        states[key(agent)] = state(agent).copy(liveDrawdownUsd = 0.0, disabledAfterLoss = false, switch = AgentSwitch.LIVE)
    }

    /** Why this agent may not open an order on this account, or null. Exits are never checked here. */
    fun refusal(agent: String, live: Boolean): String? {
        val s = state(agent)
        return when {
            s.switch == AgentSwitch.OFF -> "Agent permission: $agent is switched Off."
            
            live && s.disabledAfterLoss ->
                "Agent permission: $agent was disabled after a Live loss of ${money(s.liveDrawdownUsd)} USDT. Restore it to allow new entries."
            else -> null
        }
    }

    fun opened(ticket: AgentTicket) {
        tickets += ticket.copy(agent = key(ticket.agent))
        while (tickets.size > MAX_TICKETS) tickets.removeAt(0)
    }

    /** Credits a confirmed Live close; crossing the configured loss threshold disables new entries. */
    fun closed(mode: String, symbol: String, side: String, pnlUsd: Double, closedAtMs: Long): String? {
        val index = tickets.indexOfFirst {
            it.mode.equals(mode, true) && it.symbol == symbol && it.side.equals(side, true) && closedAtMs >= it.atMs - CLOCK_SKEW_MS
        }
        if (index < 0 || !pnlUsd.isFinite()) return null
        val agent = tickets.removeAt(index).agent
        val s = state(agent)
        if (!mode.equals("live", true)) return null
        val drawdown = (s.liveDrawdownUsd - pnlUsd).coerceAtLeast(0.0)
        val disable = !s.disabledAfterLoss && lossLimitUsd > 0.0 && drawdown >= lossLimitUsd
        states[agent] = s.copy(liveDrawdownUsd = drawdown, disabledAfterLoss = s.disabledAfterLoss || disable,
            switch = if (disable) AgentSwitch.OFF else s.switch)
        return if (disable) "$agent disabled after a Live loss of ${money(drawdown)} USDT (limit ${money(lossLimitUsd)} USDT)." else null
    }

    fun encode(): String = JSONObject().put("limit", lossLimitUsd)
        .put("agents", JSONObject().also { all ->
            states.forEach { (k, s) ->
                all.put(k, JSONObject().put("switch", s.switch.name).put("dd", s.liveDrawdownUsd).put("disabledAfterLoss", s.disabledAfterLoss))
            }
        })
        .put("tickets", JSONArray(tickets.map { JSONObject().put("a", it.agent).put("m", it.mode).put("s", it.symbol).put("d", it.side).put("t", it.atMs) }))
        .toString()

    fun decode(text: String) {
        val root = JSONObject(text)
        setLossLimit(root.optDouble("limit", 0.0))
        states.clear()
        tickets.clear()
        root.optJSONObject("agents")?.let { all ->
            all.keys().forEach { k ->
                val o = all.getJSONObject(k)
                // An unreadable switch is treated as Off: a damaged file must never widen what an agent may do.
                val storedSwitch = o.optString("switch")
                // Old retired-mode permissions are migrated to Off; never grant real-money permission from them.
                val switch = when (storedSwitch) { "LIVE" -> AgentSwitch.LIVE; else -> AgentSwitch.OFF }
                val disabled = o.optBoolean("disabledAfterLoss", o.optBoolean("demoted"))
                states[k] = AgentState(switch, o.optDouble("dd", 0.0), disabled)
            }
        }
        root.optJSONArray("tickets")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val mode = o.getString("m")
                if (mode.equals("live", true)) {
                    tickets += AgentTicket(o.getString("a"), mode, o.getString("s"), o.getString("d"), o.getLong("t"))
                }
            }
        }
    }

    private fun money(v: Double) = String.format(Locale.US, "%.2f", v)

    companion object {
        private const val MAX_TICKETS = 200
        private const val CLOCK_SKEW_MS = 120_000L
        fun key(agent: String): String = agent.trim().lowercase(Locale.US)
    }
}

/** Process-wide, persisted switches. Every automated order is checked against this before it is sent. */
object AgentControls {
    private const val ALL_LIVE_KEY = "all_live_v1"
    private val book = AgentControlBook()
    private var prefs: SharedPreferences? = null

    /** Bumped on every change so Compose screens redraw. */
    var version by mutableStateOf(0)
        private set

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_agent_controls", Context.MODE_PRIVATE)
        prefs = p
        p.getString("book", null)?.let { runCatching { book.decode(it) } }
        // Initialize only newly discovered agents as Live. Existing Off or retired-mode permissions are preserved safely.
        if (!p.getBoolean(ALL_LIVE_KEY, false)) {
            val known = book.agents()
            roster().forEach { (id, _) ->
                val key = AgentControlBook.key(id)
                if (key !in known) book.setSwitch(key, AgentSwitch.LIVE)
            }
            p.edit().putString("book", book.encode()).putBoolean(ALL_LIVE_KEY, true).apply()
        }
        version++
    }

    /** Every automated trader by the id it orders under, plus any other id already seen. */
    @Synchronized
    fun roster(): List<Pair<String, String>> {
        val known = LinkedHashMap<String, String>()
        fun add(id: String, label: String) { known.getOrPut(AgentControlBook.key(id)) { label } }
        com.scalper.bot.engine.ScalperBotPersona.values().forEach { add(it.botName, "${it.botName} (scalper)") }
        DayTradingBotPersona.values().forEach { add(it.botId, "${it.displayName} (day department)") }
        add(TradingDept.SCALPING.name, "Scalping department")
        RetestAgent.values().forEach { add(it.id, "Retest ${it.symbol}") }
        DayStyle.bots.forEach { add(it.first, "${it.second} (day test)") }
        add("forex", "Forex day squad")
        book.agents().forEach { add(it, it) }
        return known.toList()
    }

    @Synchronized fun state(agent: String): AgentState = book.state(agent)
    @Synchronized fun lossLimitUsd(): Double = book.lossLimitUsd
    @Synchronized fun refusal(agent: String, mode: String): String? = book.refusal(agent, mode.equals("live", true))
    @Synchronized fun setSwitch(agent: String, value: AgentSwitch) { book.setSwitch(agent, value); save() }
    @Synchronized fun setLossLimit(usd: Double) { book.setLossLimit(usd); save() }
    @Synchronized fun restore(agent: String) { book.restore(agent); save() }

    @Synchronized
    fun opened(agent: String, mode: String, symbol: String, side: String) {
        book.opened(AgentTicket(agent, mode, symbol, side, System.currentTimeMillis()))
        save()
    }

    fun closed(mode: String, symbol: String, side: String, pnlUsd: Double, closedAtMs: Long) {
        val message = synchronized(this) { book.closed(mode, symbol, side, pnlUsd, closedAtMs).also { save() } } ?: return
        AutoTradeController.log("[AGENT PERMISSION] $message")
        TelegramBridge.alert(message)
    }

    private fun save() {
        prefs?.edit()?.putString("book", book.encode())?.apply()
        version++
    }
}
