package com.scalper.bot.agents

import com.scalper.bot.strategy.StrategyCodec
import com.scalper.bot.trading.Evidence
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Saves strategy results, the hypothesis ledger and trade reports to one JSON file in app-private storage,
 * so good strategies are reused and bad ideas are remembered across launches. Contains no credentials.
 * Loading treats the file as untrusted: malformed or invalid entries are skipped, never executed.
 */
class AgentStore(private val file: File) {
    @Synchronized
    fun save(book: StrategyBook, ledger: HypothesisLedger, reports: List<TradeReport>) {
        val root = JSONObject().put("v", 1)
        root.put("book", JSONArray().also { a ->
            book.snapshot().forEach { e ->
                a.put(
                    JSONObject().put("spec", StrategyCodec.specToJson(e.spec)).put("status", e.status.name)
                        .put("dd", e.backtestMaxDd).put("outcomes", JSONArray(e.outcomes.takeLast(200)))
                )
            }
        })
        root.put("ledger", JSONArray().also { a ->
            ledger.entries().forEach { l ->
                a.put(
                    JSONObject().put("fp", l.fingerprint).put("id", l.specId).put("sym", l.symbol).put("reg", l.regime)
                        .put("stage", l.stage).put("why", l.reason).put("at", l.atMs).put("parent", l.parentId ?: JSONObject.NULL).put("session", l.session).put("permanent", true).put("findings", Evidence.encode(l.findings))
                )
            }
        })
        root.put("reports", JSONArray().also { a -> reports.take(200).forEach { a.put(TradeReportJson.toJson(it)) } })
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) { file.writeText(root.toString()); tmp.delete() }
    }

    /** Restores into [book] and [ledger]; returns the saved trade reports (newest first). */
    @Synchronized
    fun load(book: StrategyBook, ledger: HypothesisLedger): List<TradeReport> {
        if (!file.exists()) return emptyList()
        return try {
            val root = JSONObject(file.readText())
            val b = root.optJSONArray("book") ?: JSONArray()
            for (i in 0 until b.length()) {
                val o = b.getJSONObject(i)
                val spec = StrategyCodec.specFromJson(o.getJSONObject("spec")) ?: continue
                val status = try { StrategyStatus.valueOf(o.getString("status").let { if (it == "\u0050APER_APPROVED") "APPROVED" else it }) } catch (e: Exception) { continue }
                val oc = o.optJSONArray("outcomes") ?: JSONArray()
                book.restore(spec, status, o.optDouble("dd", 0.0), (0 until oc.length()).map { oc.getDouble(it) })
            }
            val l = root.optJSONArray("ledger") ?: JSONArray()
            ledger.restore((0 until l.length()).mapNotNull { i ->
                try {
                    val o = l.getJSONObject(i)
                    LedgerEntry(o.getString("fp"), o.getString("id"), o.getString("sym"), o.getString("reg"), o.getString("stage"),
                        o.getString("why"), o.getLong("at"), if (o.isNull("parent")) null else o.getString("parent"), o.optString("session", "UNKNOWN"), Evidence.decode(o.optJSONArray("findings")))
                } catch (e: Exception) { null }
            })
            val r = root.optJSONArray("reports") ?: JSONArray()
            (0 until r.length()).mapNotNull { i -> try { TradeReportJson.fromJson(r.getJSONObject(i)) } catch (e: Exception) { null } }
        } catch (e: Exception) {
            emptyList() // corrupt file: start clean rather than crash or trust it
        }
    }
}
