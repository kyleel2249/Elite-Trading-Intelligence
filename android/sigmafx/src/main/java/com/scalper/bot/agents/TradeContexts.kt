package com.scalper.bot.agents

import java.io.File

/** What was known when a trade was opened: when, and which strategies voted for it. */
data class TradeContext(val openedAtMs: Long, val details: List<String>)

/** Persisted entry context, so the closing report can name the strategies used even after a restart. */
object TradeContexts {
    private const val CAP = 200
    private const val SEP = '\u001F'
    private var file: File? = null
    private val items = LinkedHashMap<String, TradeContext>()

    private fun key(mode: String, symbol: String, side: String, tag: String = "") =
        "${mode.uppercase()}|$symbol|${side.uppercase()}" + if (tag.isEmpty()) "" else "|$tag"
    private fun clean(s: String) = s.replace('\n', ' ').replace('\t', ' ').replace(SEP, ' ')

    @Synchronized
    fun init(f: File) {
        file = f
        items.clear()
        if (f.isFile) f.readLines().forEach { line ->
            val p = line.split('\t')
            val at = p.getOrNull(1)?.toLongOrNull()
            if (p.size == 3 && at != null) items[p[0]] = TradeContext(at, p[2].split(SEP).filter { it.isNotEmpty() })
        }
    }

    @Synchronized
    fun put(mode: String, symbol: String, side: String, context: TradeContext, tag: String = "") {
        val k = key(mode, symbol, side, tag)
        items.remove(k)
        items[k] = context.copy(details = context.details.map(::clean))
        while (items.size > CAP) items.remove(items.keys.first())
        save()
    }

    /** Returns and removes the context of the trade being closed. */
    @Synchronized
    fun take(mode: String, symbol: String, side: String, tag: String = ""): TradeContext? =
        (items.remove(key(mode, symbol, side, tag)) ?: items.remove(key(mode, symbol, side))).also { if (it != null) save() }

    private fun save() {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            f.writeText(items.entries.joinToString("") { "${it.key}\t${it.value.openedAtMs}\t${it.value.details.joinToString(SEP.toString())}\n" })
        } catch (_: Exception) { /* the in-memory map still works this session */ }
    }
}
