package com.scalper.bot.agents

import org.json.JSONArray
import org.json.JSONObject

/** JSON form of a [TradeReport], shared by the agent memory file and the permanent journal. */
internal object TradeReportJson {
    fun toJson(r: TradeReport) = JSONObject()
        .put("id", r.id).put("at", r.atMs).put("sym", r.symbol).put("brk", r.broker).put("side", r.side)
        .put("sid", r.strategyId ?: JSONObject.NULL).put("entry", r.entryPrice).put("exit", r.exitPrice)
        .put("pct", r.pnlPct).put("usd", r.pnlUsd).put("why", r.exitReason).put("mode", r.dataMode)
        .put("panel", JSONArray(r.panel)).put("pf", r.expectedPf ?: JSONObject.NULL).put("notes", JSONArray(r.notes)).put("executionMode", r.executionMode).put("openedAt", r.openedAtMs).put("entrySession", r.entrySession).put("exitSession", r.exitSession).put("strategyVersion", r.strategyVersion ?: JSONObject.NULL)
        .put("grossPnlUsd", r.grossPnlUsd ?: JSONObject.NULL).put("feesUsd", r.feesUsd ?: JSONObject.NULL).put("fundingUsd", r.fundingUsd ?: JSONObject.NULL)
        .put("probabilityPct", r.probabilityPct ?: JSONObject.NULL).put("probabilitySampleTrades", r.probabilitySampleTrades)
        .put("responsibleAgents", JSONArray(r.responsibleAgents)).put("tactics", JSONArray(r.tactics))
        .put("analysis", JSONArray(r.analysis)).put("recommendations", JSONArray(r.recommendations))

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    fun fromJson(o: JSONObject) = TradeReport(
        o.getString("id"), o.getLong("at"), o.getString("sym"), o.getString("brk"), o.getString("side"),
        if (o.isNull("sid")) null else o.getString("sid"), o.getDouble("entry"), o.getDouble("exit"),
        o.getDouble("pct"), o.getDouble("usd"), o.getString("why"), o.getString("mode"),
        strings(o.getJSONArray("panel")), if (o.isNull("pf")) null else o.getDouble("pf"), strings(o.getJSONArray("notes")), o.optString("executionMode", "LIVE"), o.optLong("openedAt", 0L), o.optString("entrySession", "UNKNOWN"), o.optString("exitSession", "UNKNOWN"), if (o.isNull("strategyVersion")) null else o.optString("strategyVersion"),
        if (o.isNull("grossPnlUsd")) null else o.optDouble("grossPnlUsd"),
        if (o.isNull("feesUsd")) null else o.optDouble("feesUsd"),
        if (o.isNull("fundingUsd")) null else o.optDouble("fundingUsd"),
        if (o.isNull("probabilityPct")) null else o.optDouble("probabilityPct"),
        o.optInt("probabilitySampleTrades", 0),
        if (o.has("responsibleAgents")) strings(o.getJSONArray("responsibleAgents")) else emptyList(),
        if (o.has("tactics")) strings(o.getJSONArray("tactics")) else emptyList(),
        if (o.has("analysis")) strings(o.getJSONArray("analysis")) else emptyList(),
        if (o.has("recommendations")) strings(o.getJSONArray("recommendations")) else emptyList()
    )
}
