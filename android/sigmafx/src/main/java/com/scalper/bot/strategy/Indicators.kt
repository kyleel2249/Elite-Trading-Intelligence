package com.scalper.bot.strategy

import kotlin.math.abs
import kotlin.math.max

/** Indicator series; positions without enough history are NaN. No value ever uses future bars. */
object Indicators {
    private fun nan(n: Int) = DoubleArray(n) { Double.NaN }

    fun sma(v: DoubleArray, n: Int): DoubleArray {
        val out = nan(v.size)
        if (n < 1 || v.size < n) return out
        var sum = 0.0
        for (i in v.indices) {
            sum += v[i]
            if (i >= n) sum -= v[i - n]
            if (i >= n - 1) out[i] = sum / n
        }
        return out
    }

    fun ema(v: DoubleArray, n: Int): DoubleArray {
        val out = nan(v.size)
        if (n < 1 || v.size < n) return out
        var seed = 0.0
        for (i in 0 until n) seed += v[i]
        var prev = seed / n
        out[n - 1] = prev
        val k = 2.0 / (n + 1)
        for (i in n until v.size) {
            prev = v[i] * k + prev * (1 - k)
            out[i] = prev
        }
        return out
    }

    /** Wilder RSI. */
    fun rsi(c: DoubleArray, n: Int): DoubleArray {
        val out = nan(c.size)
        if (n < 1 || c.size <= n) return out
        var gain = 0.0
        var loss = 0.0
        for (i in 1..n) {
            val d = c[i] - c[i - 1]
            if (d >= 0) gain += d else loss -= d
        }
        var avgG = gain / n
        var avgL = loss / n
        out[n] = toRsi(avgG, avgL)
        for (i in n + 1 until c.size) {
            val d = c[i] - c[i - 1]
            avgG = (avgG * (n - 1) + max(d, 0.0)) / n
            avgL = (avgL * (n - 1) + max(-d, 0.0)) / n
            out[i] = toRsi(avgG, avgL)
        }
        return out
    }

    private fun toRsi(g: Double, l: Double): Double = if (l == 0.0) (if (g == 0.0) 50.0 else 100.0) else 100.0 - 100.0 / (1.0 + g / l)

    /** Wilder ATR in price units. */
    fun atr(h: DoubleArray, l: DoubleArray, c: DoubleArray, n: Int): DoubleArray {
        val out = nan(c.size)
        if (n < 1 || c.size < n) return out
        val tr = DoubleArray(c.size)
        tr[0] = h[0] - l[0]
        for (i in 1 until c.size) {
            tr[i] = max(h[i] - l[i], max(abs(h[i] - c[i - 1]), abs(l[i] - c[i - 1])))
        }
        var seed = 0.0
        for (i in 0 until n) seed += tr[i]
        var prev = seed / n
        out[n - 1] = prev
        for (i in n until c.size) {
            prev = (prev * (n - 1) + tr[i]) / n
            out[i] = prev
        }
        return out
    }

    /** Rate of change in percent over n bars. */
    fun roc(c: DoubleArray, n: Int): DoubleArray {
        val out = nan(c.size)
        if (n < 1) return out
        for (i in n until c.size) if (c[i - n] != 0.0) out[i] = (c[i] / c[i - n] - 1.0) * 100.0
        return out
    }
}
