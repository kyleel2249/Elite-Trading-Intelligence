package com.scalper.bot.agents

import com.scalper.bot.data.ExecutionRepository
import com.scalper.bot.data.ForexMarketUniverse
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.trading.DeptDecision
import com.scalper.bot.trading.DeptSignal
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.ForexCfdGovernance
import com.scalper.bot.trading.ForexEntryFilters
import com.scalper.bot.trading.ForexPairStore
import com.scalper.bot.trading.TradingDept
import com.scalper.bot.trading.MarketCandle
import com.scalper.bot.trading.TrendAnalysisEngine
import com.scalper.bot.trading.IctFibonacciConfluence
import com.scalper.bot.trading.toJson
import com.scalper.bot.strategy.Series
import com.scalper.bot.risk.OrderIntent
import org.json.JSONObject

data class ForexScalpCycleReport(
    val symbol:String,val decision:DeptDecision,val session:String?,val executionStatus:String,
    val executionMessage:String,val h1Bars:Int,val m1Bars:Int
)

/** Candle-based CFD scalp model; unlike crypto scalping it does not invent order-flow data unavailable from Bitget CFD. */
object ForexScalpCycleRunner {
    suspend fun run(symbol:String,capitalUsd:Double,leverage:Int):ForexScalpCycleReport? {
        val pair=ForexMarketUniverse.normaliseBitgetForexCfdSymbol(symbol)
        if(com.scalper.bot.trading.GbpUsdStrategyLock.disabledFor(pair))return null // GBPUSD trades only the GBPUSD Multi-Timeframe Strategy
        if(!ForexMarketUniverse.isBitgetForexCfd(pair)||pair !in ForexPairStore.selection.scalping)return null
        val session=SessionRuntime.current()?.name
        if(session==null)return ForexScalpCycleReport(pair,DeptDecision(null,"The FX market is closed"),session,"WAITING","FX market closed",0,0)
        val h1=MarketRepository.forexKlines(pair,"1h",120)
        val m1=MarketRepository.forexKlines(pair,"1m",300)
        if(h1.size<55||m1.size<80)return ForexScalpCycleReport(pair,DeptDecision(null,"Insufficient validated CFD H1/M1 candles"),session,"DATA_UNAVAILABLE","Bitget CFD history is insufficient; synthetic candles are never substituted.",h1.size,m1.size)
        if(System.currentTimeMillis()-h1.last().t>2*60*60_000L||System.currentTimeMillis()-m1.last().t>2*60_000L)
            return ForexScalpCycleReport(pair,DeptDecision(null,"Bitget CFD H1/M1 candles are stale"),session,"DATA_UNAVAILABLE","Stale CFD candles; no order was submitted.",h1.size,m1.size)
        val hClose=h1.map{it.c}.toDoubleArray()
        val close=m1.map{it.c}.toDoubleArray()
        val high=m1.map{it.h}.toDoubleArray()
        val low=m1.map{it.l}.toDoubleArray()
        val open=m1.map{it.o}.toDoubleArray()
        val h20=Indicators.ema(hClose,20);val h50=Indicators.ema(hClose,50)
        val e9=Indicators.ema(close,9);val e21=Indicators.ema(close,21)
        val rsi=Indicators.rsi(close,14);val atr=Indicators.atr(high,low,close,14)
        val last=close.lastIndex;val hLast=hClose.lastIndex
        val valid=listOf(h20[hLast],h50[hLast],e9[last],e21[last],rsi[last],atr[last]).all{it.isFinite()}
        if(!valid||atr[last]<=0||close[last]<=0)return ForexScalpCycleReport(pair,DeptDecision(null,"Forex scalp indicators are not ready"),session,"WAITING","Indicator warm-up required",h1.size,m1.size)
        // Trend intelligence is attached to every eligible Live signal as auditable context.
        // It remains advisory until independently calibrated; existing session, risk and server execution gates stay authoritative.
        val h1Trend = TrendAnalysisEngine.evaluate(h1.map { MarketCandle(it.t, it.o, it.h, it.l, it.c, it.v) })
        val m1Trend = TrendAnalysisEngine.evaluate(m1.map { MarketCandle(it.t, it.o, it.h, it.l, it.c, it.v) })
        val longBias=h20[hLast]>h50[hLast]
        val shortBias=h20[hLast]<h50[hLast]
        val from=(last-2).coerceAtLeast(0)
        val tolerance=(if(EntryPolicy.open).75 else .25)*atr[last]
        val longRsi=if(EntryPolicy.open)50.0..75.0 else 52.0..68.0
        val shortRsi=if(EntryPolicy.open)25.0..50.0 else 32.0..48.0
        val longPullback=(from..last).any{low[it]<=e9[it]+tolerance}
        val shortPullback=(from..last).any{high[it]>=e9[it]-tolerance}
        val long=longBias&&e9[last]>e21[last]&&close[last]>e9[last]&&close[last]>open[last]&&rsi[last] in longRsi&&longPullback
        val short=shortBias&&e9[last]<e21[last]&&close[last]<e9[last]&&close[last]<open[last]&&rsi[last] in shortRsi&&shortPullback
        val direction=when{long->1;short->-1;else->0}
        if(direction==0)return ForexScalpCycleReport(pair,DeptDecision(null,"Waiting for H1 trend, M1 EMA alignment, pullback rejection and RSI confirmation"),session,"NO_SIGNAL","No qualified candle-based scalp setup",h1.size,m1.size)
        if(ForexEntryFilters.marketClosed(m1.last().t+60_000L))return ForexScalpCycleReport(pair,DeptDecision(null,"FX market is closed"),session,"WAITING","FX market is closed (Friday 22:00 to Sunday 22:00 UTC)",h1.size,m1.size)
        com.scalper.bot.trading.DeptRecords.currencyBlackout(ForexEntryFilters.currencies(pair),System.currentTimeMillis())?.let{
            return ForexScalpCycleReport(pair,DeptDecision(null,it),session,"NEWS_BLACKOUT","Oracle: $it",h1.size,m1.size)
        }
        val sl=(atr[last]*1.5/close[last]*100).coerceAtLeast(.03)
        if(sl>.80)return ForexScalpCycleReport(pair,DeptDecision(null,"ATR stop exceeds the scalp risk ceiling"),session,"RISK_BLOCKED","Volatility is too high for the configured scalp stop",h1.size,m1.size)
        val signal=DeptSignal(TradingDept.SCALPING,direction,72,sl*1.8,sl,m1.last().t,
            listOf("forex_cfd_scalp","h1_ema_trend","m1_ema_alignment","m1_pullback_rejection","rsi_confirmation",
                "trend_engine_h1_${h1Trend.state.name.lowercase()}","trend_engine_m1_${m1Trend.state.name.lowercase()}"),
            (listOf("H1 EMA20/EMA50 trend alignment","M1 EMA9/EMA21 momentum alignment","Recent M1 pullback reclaimed the fast EMA","RSI confirms directional momentum",
                "Trend engine H1: ${h1Trend.direction} / ${h1Trend.state}, strength ${h1Trend.strength}/100",
                "Trend engine M1: ${m1Trend.direction} / ${m1Trend.state}, strength ${m1Trend.strength}/100") +
                h1Trend.warnings + m1Trend.warnings),
            botId="forex_scalp_momentum",botName="Forex Momentum Scalper")
        val ictFib = IctFibonacciConfluence.evaluate(Series.from(m1), direction)
        val enrichedSignal = signal.copy(
            tags = signal.tags + ("ict_fibonacci_" + ictFib.scoreBand),
            reasons = signal.reasons + ("ICT/Fibonacci " + ictFib.score + "/100: " + ictFib.note +
                "; OTE " + (ictFib.oteLow ?: "n/a") + ".." + (ictFib.oteHigh ?: "n/a"))
        )
        val decision=DeptDecision(enrichedSignal,"Bitget Forex CFD M1 momentum/pullback scalp qualified")
        val evidence=JSONObject().apply{
            put("observedAtMs",System.currentTimeMillis());put("h1Bias",signal.side)
            put("m1Pullback",true);put("m1Momentum",true);put("rsiConfirmed",true)
            put("ictFibonacci", ictFib.toJson())
            put("trendAnalysis", JSONObject().apply {
                put("h1State",h1Trend.state.name);put("h1Direction",h1Trend.direction.name);put("h1Strength",h1Trend.strength)
                put("m1State",m1Trend.state.name);put("m1Direction",m1Trend.direction.name);put("m1Strength",m1Trend.strength)
                put("calibratedProbability",false);put("executionAuthority","ADVISORY_ONLY")
            })
        }
        ForexCfdGovernance.attach(pair,"FOREX:SCALP_EMA_MOMENTUM",
            "H1 EMA20/EMA50 trend defines the directional structure",
            "M1 pullback to EMA9 followed by a closed-candle rejection",
            "M1 EMA9/EMA21 alignment and RSI confirmation")
        val intent=OrderIntent(pair,"Bitget",signal.side,capitalUsd,leverage,signal.tpPercent,signal.slPercent)
        val mode=TradingModeStore.current()
        val result=ExecutionRepository.placeForexCfdOrder(
            intent,requestedMode=mode,botName=signal.botName,botId=signal.botId,
            strategyId="FOREX:SCALP_EMA_MOMENTUM",session=session?:"CLOSED",
            sessionEvidence=evidence,agent="scalping"
        )
        val status=when{
            result.accepted&&mode==TradingModeStore.LIVE->"LIVE_ACCEPTED"
            result.accepted->"LIVE_OPENED"
            result.message.contains("uncertain",ignoreCase=true)->"AMBIGUOUS_RECONCILIATION_REQUIRED"
            else->"SERVER_REJECTED"
        }
        return ForexScalpCycleReport(pair,decision,session,status,result.message,h1.size,m1.size)
    }
}
