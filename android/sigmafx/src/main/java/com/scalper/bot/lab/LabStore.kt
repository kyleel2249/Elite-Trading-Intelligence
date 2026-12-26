package com.scalper.bot.lab

import org.json.JSONArray
import org.json.JSONObject

/** Keeps the last backtest on the phone, so the lab is not empty after a restart. Trades are stored; every statistic is recomputed on load. */
object LabStore {
    class Saved(val results: List<LabResult>, val markets: List<MarketView>, val atMs: Long)

    private fun encodeCell(c: ParamCell): JSONArray =
        JSONArray().put(c.slAtr).put(c.rewardRisk).put(c.isTrades).put(c.isNetPct).put(c.isProfitFactor ?: -1.0).put(c.oosTrades).put(c.oosNetPct).put(c.oosProfitFactor ?: -1.0)

    private fun decodeCell(a: JSONArray): ParamCell = ParamCell(
        a.getDouble(0), a.getDouble(1), a.getInt(2), a.getDouble(3), a.getDouble(4).takeIf { it >= 0.0 },
        a.getInt(5), a.getDouble(6), a.getDouble(7).takeIf { it >= 0.0 }
    )

    fun encode(results: List<LabResult>, markets: List<MarketView>, atMs: Long): String {
        val resultArray = JSONArray()
        for (r in results) {
            val rows = JSONArray()
            for (t in r.trades) rows.put(JSONArray().put(t.entryMs).put(t.exitMs).put(t.side).put(t.netPct).put(t.reason).put(t.regime).put(t.session))
            val o = JSONObject()
                .put("kind", r.target.kind.name).put("id", r.target.id).put("label", r.target.label)
                .put("symbol", r.target.symbol).put("interval", r.target.interval)
                .put("bars", r.bars).put("first", r.firstMs).put("last", r.lastMs).put("at", r.atMs)
                .put("trades", rows)
            r.benchmarkPct?.let { o.put("bench", it) }
            r.optimization?.let { opt -> o.put("opt", JSONArray().also { cells -> opt.cells.forEach { cells.put(encodeCell(it)) } }) }
            resultArray.put(o)
        }
        val marketArray = JSONArray()
        for (m in markets) {
            marketArray.put(JSONObject().put("symbol", m.symbol).put("regime", m.regime).put("atr", m.atrPct).put("move", m.moveDayPct)
                .put("hold", m.holdPct).put("best", JSONArray(m.bestNow)))
        }
        return JSONObject().put("at", atMs).put("results", resultArray).put("markets", marketArray).toString()
    }

    fun decode(text: String): Saved? = try {
        val root = JSONObject(text)
        val results = ArrayList<LabResult>()
        val array = root.getJSONArray("results")
        for (i in 0 until array.length()) {
            try {
                val o = array.getJSONObject(i)
                val target = LabTarget(LabKind.valueOf(o.getString("kind")), o.getString("id"), o.getString("label"), o.getString("symbol"), o.getString("interval"))
                val rows = o.getJSONArray("trades")
                val trades = (0 until rows.length()).map { k ->
                    val r = rows.getJSONArray(k)
                    LabTrade(r.getLong(0), r.getLong(1), r.getInt(2), r.getDouble(3), r.getString(4), r.optString(5, ""), r.optString(6, ""))
                }
                var result = LabAnalyzer.analyze(target, trades, o.getInt("bars"), o.getLong("first"), o.getLong("last"), o.getLong("at"))
                val bench = o.optDouble("bench")
                if (!bench.isNaN()) result = result.copy(benchmarkPct = bench)
                val cells = o.optJSONArray("opt")?.let { c -> (0 until c.length()).map { k -> decodeCell(c.getJSONArray(k)) } }
                if (cells != null) result = LabOptimizer.withOptimization(result, LabOptimizer.summarize(cells))
                results += result
            } catch (_: Exception) {
                // One damaged result must not lose the rest.
            }
        }
        val marketArray = root.optJSONArray("markets")
        val markets = if (marketArray == null) emptyList() else (0 until marketArray.length()).mapNotNull { i ->
            try {
                val m = marketArray.getJSONObject(i)
                val best = m.getJSONArray("best")
                MarketView(m.getString("symbol"), m.getString("regime"), m.getDouble("atr"), m.getDouble("move"), (0 until best.length()).map { best.getString(it) }, m.optDouble("hold", 0.0))
            } catch (_: Exception) {
                null
            }
        }
        if (results.isEmpty()) null else Saved(results, markets, root.optLong("at", 0L))
    } catch (_: Exception) {
        null
    }
}
