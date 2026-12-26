package com.scalper.bot.strategy

import com.scalper.bot.data.Kline

/** Column-oriented OHLCV candles, oldest first. */
class Series(
    val t: LongArray,
    val o: DoubleArray,
    val h: DoubleArray,
    val l: DoubleArray,
    val c: DoubleArray,
    val v: DoubleArray
) {
    val size: Int get() = c.size

    /** Copy of bars [from, to). Used to hand design-phase agents a view that structurally excludes sealed data. */
    fun slice(from: Int, to: Int): Series = Series(
        t.copyOfRange(from, to), o.copyOfRange(from, to), h.copyOfRange(from, to),
        l.copyOfRange(from, to), c.copyOfRange(from, to), v.copyOfRange(from, to)
    )

    companion object {
        fun from(k: List<Kline>): Series = Series(
            LongArray(k.size) { k[it].t },
            DoubleArray(k.size) { k[it].o },
            DoubleArray(k.size) { k[it].h },
            DoubleArray(k.size) { k[it].l },
            DoubleArray(k.size) { k[it].c },
            DoubleArray(k.size) { k[it].v }
        )
    }
}
