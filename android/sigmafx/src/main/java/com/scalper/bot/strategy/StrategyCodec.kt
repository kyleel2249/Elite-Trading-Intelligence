package com.scalper.bot.strategy

import org.json.JSONArray
import org.json.JSONObject

/** JSON (de)serialisation for strategies, so approved strategies can be saved and reused. */
object StrategyCodec {
    fun operandToJson(o: Operand): JSONObject = when (o) {
        Close -> JSONObject().put("k", "close")
        is Ema -> JSONObject().put("k", "ema").put("n", o.n)
        is Sma -> JSONObject().put("k", "sma").put("n", o.n)
        is Rsi -> JSONObject().put("k", "rsi").put("n", o.n)
        is Roc -> JSONObject().put("k", "roc").put("n", o.n)
        is AtrPct -> JSONObject().put("k", "atrpct").put("n", o.n)
        is Const -> JSONObject().put("k", "const").put("x", o.x)
    }

    fun operandFromJson(j: JSONObject): Operand = when (j.getString("k")) {
        "close" -> Close
        "ema" -> Ema(j.getInt("n"))
        "sma" -> Sma(j.getInt("n"))
        "rsi" -> Rsi(j.getInt("n"))
        "roc" -> Roc(j.getInt("n"))
        "atrpct" -> AtrPct(j.getInt("n"))
        "const" -> Const(j.getDouble("x"))
        else -> throw IllegalArgumentException("unknown operand")
    }

    private fun condToJson(c: Condition) = JSONObject()
        .put("l", operandToJson(c.left)).put("op", c.op.name).put("r", operandToJson(c.right))

    private fun condFromJson(j: JSONObject) =
        Condition(operandFromJson(j.getJSONObject("l")), Op.valueOf(j.getString("op")), operandFromJson(j.getJSONObject("r")))

    fun specToJson(s: StrategySpec): JSONObject = JSONObject()
        .put("id", s.id).put("family", s.family)
        .put("long", JSONArray().also { a -> s.longEntry.forEach { a.put(condToJson(it)) } })
        .put("short", JSONArray().also { a -> s.shortEntry.forEach { a.put(condToJson(it)) } })
        .put("tp", s.tpPct).put("sl", s.slPct).put("maxBars", s.maxBars)

    /** Returns null for anything malformed or failing validation: saved files are untrusted input. */
    fun specFromJson(j: JSONObject): StrategySpec? = try {
        val la = j.getJSONArray("long")
        val sa = j.getJSONArray("short")
        val spec = StrategySpec(
            id = j.getString("id"), family = j.getString("family"),
            longEntry = (0 until la.length()).map { condFromJson(la.getJSONObject(it)) },
            shortEntry = (0 until sa.length()).map { condFromJson(sa.getJSONObject(it)) },
            tpPct = j.getDouble("tp"), slPct = j.getDouble("sl"), maxBars = j.getInt("maxBars")
        )
        if (StrategyValidator.validate(spec).isEmpty()) spec else null
    } catch (e: Exception) {
        null
    }

    private fun r2(d: Double) = Math.round(d * 100.0) / 100.0

    /** Identity of an idea independent of its display id. Two specs with the same rules and risk are the same idea. */
    fun fingerprint(s: StrategySpec): String =
        "${s.family}|L:${s.longEntry.joinToString(",")}|S:${s.shortEntry.joinToString(",")}|tp${r2(s.tpPct)}|sl${r2(s.slPct)}|mb${s.maxBars}"
}
