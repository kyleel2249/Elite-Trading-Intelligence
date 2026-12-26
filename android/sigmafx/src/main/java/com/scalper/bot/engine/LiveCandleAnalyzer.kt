package com.scalper.bot.engine

import com.scalper.bot.data.Kline
import com.scalper.bot.data.MarketParsers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns real exchange klines into the [CandleAnalysis] rows the Market chart and [QuantitativeEngine] consume.
 * Everything is computed from the supplied candles: EMA20/50, window VWAP, Bollinger(20,2), Wilder RSI(14), StochRSI %K,
 * MACD(12,26,9) histogram, OBV, Wilder ATR(14) and RVOL (volume / mean of up to 20 prior candles).
 */
object LiveCandleAnalyzer {
    fun analyze(klines: List<Kline>): List<CandleAnalysis> {
        val valid = klines.filter { MarketParsers.isValidOhlc(it.t, it.o, it.h, it.l, it.c, it.v) }.distinctBy { it.t }.sortedBy { it.t }
        if (valid.isEmpty()) return emptyList()
        val n = valid.size
        val close = DoubleArray(n) { valid[it].c }
        val ema20 = ema(close, 20)
        val ema50 = ema(close, 50)
        val rsi = wilderRsi(close, 14)
        val stoch = stochRsiK(rsi, 14, 3)
        val ema12 = ema(close, 12)
        val ema26 = ema(close, 26)
        val macdLine = DoubleArray(n) { ema12[it] - ema26[it] }
        val signal = ema(macdLine, 9)
        val atr = wilderAtr(valid, 14)
        val fmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

        var cumPv = 0.0; var cumV = 0.0; var obv = 0.0
        val out = ArrayList<CandleAnalysis>(n)
        for (i in 0 until n) {
            val k = valid[i]
            val typical = (k.h + k.l + k.c) / 3.0
            cumPv += typical * k.v; cumV += k.v
            val vwap = if (cumV > 0.0) cumPv / cumV else k.c
            if (i > 0) obv += when { k.c > valid[i - 1].c -> k.v; k.c < klines[i - 1].c -> -k.v; else -> 0.0 }

            val from = max(0, i - 19)
            val win = close.copyOfRange(from, i + 1)
            val mean = win.average()
            val sd = sqrt(win.sumOf { (it - mean) * (it - mean) } / win.size)

            val volFrom = max(0, i - 20)
            val rvol = if (i == 0) 1.0 else {
                val prior = (volFrom until i).map { valid[it].v }.average()
                if (prior > 0.0) k.v / prior else 1.0
            }

            out += CandleAnalysis(
                time = fmt.format(Date(k.t)),
                open = k.o.f(), high = k.h.f(), low = k.l.f(), close = k.c.f(), volume = k.v.f(),
                ema20 = ema20[i].f(), ema50 = ema50[i].f(), vwap = vwap.f(),
                bbUpper = (mean + 2.0 * sd).f(), bbLower = (mean - 2.0 * sd).f(),
                rsi = rsi[i].f(), stochRsiK = stoch[i].f(),
                macdHist = (macdLine[i] - signal[i]).f(),
                obv = obv.f(), atr = atr[i].f(), rvol = rvol.f()
            )
        }
        return out
    }

    private fun Double.f(): Float = if (isFinite()) toFloat() else 0f

    fun ema(values: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(values.size)
        if (values.isEmpty()) return out
        val a = 2.0 / (period + 1)
        out[0] = values[0]
        for (i in 1 until values.size) out[i] = a * values[i] + (1 - a) * out[i - 1]
        return out
    }

    fun wilderRsi(close: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(close.size) { 50.0 }
        if (close.size <= period) return out
        var gain = 0.0; var loss = 0.0
        for (i in 1..period) {
            val d = close[i] - close[i - 1]
            if (d >= 0) gain += d else loss -= d
        }
        var avgG = gain / period; var avgL = loss / period
        out[period] = rsiOf(avgG, avgL)
        for (i in period + 1 until close.size) {
            val d = close[i] - close[i - 1]
            avgG = (avgG * (period - 1) + max(d, 0.0)) / period
            avgL = (avgL * (period - 1) + max(-d, 0.0)) / period
            out[i] = rsiOf(avgG, avgL)
        }
        return out
    }

    private fun rsiOf(g: Double, l: Double): Double = when {
        l == 0.0 && g == 0.0 -> 50.0
        l == 0.0 -> 100.0
        else -> 100.0 - 100.0 / (1.0 + g / l)
    }

    fun stochRsiK(rsi: DoubleArray, period: Int, smooth: Int): DoubleArray {
        val raw = DoubleArray(rsi.size) { i ->
            val from = max(0, i - period + 1)
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            for (j in from..i) { lo = min(lo, rsi[j]); hi = max(hi, rsi[j]) }
            if (hi - lo < 1e-9) 50.0 else (rsi[i] - lo) / (hi - lo) * 100.0
        }
        return DoubleArray(raw.size) { i ->
            val from = max(0, i - smooth + 1)
            (from..i).map { raw[it] }.average()
        }
    }

    fun wilderAtr(k: List<Kline>, period: Int): DoubleArray {
        val out = DoubleArray(k.size)
        var prev = 0.0
        for (i in k.indices) {
            val tr = if (i == 0) k[i].h - k[i].l
            else maxOf(k[i].h - k[i].l, abs(k[i].h - k[i - 1].c), abs(k[i].l - k[i - 1].c))
            prev = if (i == 0) tr else (prev * (period - 1) + tr) / period
            out[i] = prev
        }
        return out
    }
}
