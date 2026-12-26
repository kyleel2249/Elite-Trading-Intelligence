package com.scalper.bot.data

import org.json.JSONObject

data class ForexCfdInstrument(
    val symbol:String,val category:String,val digits:Int,val tradeTime:String?,
    val minVolume:Double,val maxVolume:Double,val stepVolume:Double,val tickSize:Double,
    val leverage:Double,val contractSize:Double,
    /** False for close-only, disabled or incompletely described instruments: listed, but no new entries. */
    val tradable:Boolean=true,
    /** enabled, close_only, disabled or unknown, as Bitget reports it. */
    val tradingState:String="enabled",
    /** Why the instrument cannot take new entries, when it cannot. */
    val note:String?=null
) {
    val base:String get()=category.take(3)
    val quote:String get()=category.takeLast(3)
    /** A pair without USD on either side, e.g. EUR/JPY or EUR/GBP. */
    val isCross:Boolean get()=base!="USD" && quote!="USD"
    val displayName:String get()=if(category.length==6) "$base/$quote" else category
}
data class ForexCfdQuote(val symbol:String,val bid:Double,val ask:Double,val mid:Double,val spread:Double,val spreadBps:Double,val quoteTime:Long)
data class ForexCfdSnapshot(val instruments:List<ForexCfdInstrument>,val quotes:Map<String,ForexCfdQuote>,val fetchedAt:Long)

object ForexCfdRepository {
    suspend fun snapshot():ForexCfdSnapshot {
        val catalog=ApiClient.get("/api/market/forex-instruments")
        require(catalog.code==200) { "Bitget Forex catalogue unavailable (${catalog.code})" }
        val root=JSONObject(catalog.body)
        require(root.optBoolean("ok")) { root.optString("error","Forex catalogue unavailable") }
        val rows=root.optJSONArray("instruments") ?: return ForexCfdSnapshot(emptyList(),emptyMap(),System.currentTimeMillis())
        // Every forex CFD the server lists is kept, including close-only ones, so none is hidden in the app.
        val instruments=(0 until rows.length()).mapNotNull { i ->
            val o=rows.optJSONObject(i) ?: return@mapNotNull null
            val symbol=ForexMarketUniverse.normaliseBitgetForexCfdSymbol(o.optString("symbol"))
            if (!symbol.matches(ForexMarketUniverse.CFD_SYMBOL) || !ForexMarketUniverse.isBitgetForexCfd(symbol)) return@mapNotNull null
            val min=o.optDouble("minVolume",Double.NaN)
            val max=o.optDouble("maxVolume",Double.NaN)
            val step=o.optDouble("stepVolume",Double.NaN)
            val tick=o.optDouble("tickSize",Double.NaN)
            val rulesOk=min.isFinite() && max.isFinite() && step.isFinite() && tick.isFinite() && min>0 && max>=min && step>0 && tick>0
            // Older servers did not send "tradable"; they only listed enabled instruments.
            val serverTradable=if(o.has("tradable")) o.optBoolean("tradable") else true
            val tradable=serverTradable && rulesOk
            ForexCfdInstrument(symbol,o.optString("symbolCategory",symbol.substringBefore('.')).uppercase(),o.optInt("digits",5),
                o.optString("tradeTime").takeIf { it.isNotBlank() && it!="null" },
                if(min.isFinite()) min else 0.0,if(max.isFinite()) max else 0.0,if(step.isFinite()) step else 0.0,if(tick.isFinite()) tick else 0.0,
                o.optDouble("leverage",0.0),o.optDouble("contractSize",0.0),
                tradable=tradable,
                tradingState=o.optString("tradingState","enabled").ifBlank { "enabled" },
                note=if(tradable) null else o.optString("note").takeIf { it.isNotBlank() && it!="null" }
                    ?: "Bitget did not supply complete lot and price rules; no new entries.")
        }.distinctBy { it.symbol }.sortedWith(compareByDescending<ForexCfdInstrument> { it.tradable }.thenBy { it.category })
        val tickResponse=ApiClient.get("/api/market/forex-tickers")
        val quotes=if(tickResponse.code==200) {
            val body=JSONObject(tickResponse.body); val arr=body.optJSONArray("tickers")
            if(body.optBoolean("ok") && arr!=null) (0 until arr.length()).mapNotNull { i ->
                val o=arr.optJSONObject(i) ?: return@mapNotNull null
                val bid=o.optDouble("bid",Double.NaN); val ask=o.optDouble("ask",Double.NaN)
                if(!bid.isFinite() || !ask.isFinite() || bid<=0 || ask<bid) null
                else ForexCfdQuote(ForexMarketUniverse.normaliseBitgetForexCfdSymbol(o.optString("symbol")),bid,ask,o.optDouble("mid",(bid+ask)/2),
                    o.optDouble("spread",ask-bid),o.optDouble("spreadBps",0.0),o.optLong("quoteTime"))
            }.associateBy { it.symbol } else emptyMap()
        } else emptyMap()
        return ForexCfdSnapshot(instruments,quotes,System.currentTimeMillis())
    }
}
