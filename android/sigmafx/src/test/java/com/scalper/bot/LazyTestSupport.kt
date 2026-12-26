package com.scalper.bot

import com.scalper.bot.desk.intel.LazyValues
import org.junit.Assert.assertTrue
import kotlin.math.abs

/** Compares the first [cut] values of two lazily computed series (NaN equals NaN). */
fun same(a: LazyValues<Double>, b: LazyValues<Double>, cut: Int, name: String) {
    for (i in 0 until cut) {
        val x = a[i]
        val y = b[i]
        assertTrue("$name differs at bar $i: $x vs $y", (x.isNaN() && y.isNaN()) || abs(x - y) < 1e-9)
    }
}
