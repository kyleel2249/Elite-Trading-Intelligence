package com.scalper.bot.trading

import androidx.compose.runtime.mutableStateMapOf

/** Latest plain-language reason each forex pair is waiting, blocked or traded, shown on the Forex card. */
object ForexScanStatus {
    private val notes = mutableStateMapOf<String, String>()

    fun record(symbol: String, note: String) {
        val text = note.trim().take(140)
        if (text.isNotEmpty()) notes[symbol] = text
    }

    fun note(symbol: String): String? = notes[symbol]
}
