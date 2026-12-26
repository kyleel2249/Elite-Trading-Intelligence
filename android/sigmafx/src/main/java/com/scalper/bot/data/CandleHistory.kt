package com.scalper.bot.data

import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.TreeMap

/** One page of candles: the newest ones when [endTime] is null, otherwise bars that opened before it. */
fun interface CandlePageSource {
    suspend fun page(endTime: Long?): List<Kline>
}

/** [fresh] is false when the newest page could not be read; [bars] are then only what was saved earlier. */
data class CandleHistoryResult(val bars: List<Kline>, val requests: Int, val fresh: Boolean)

/**
 * Long candle history for backtests, built page by page from newest to oldest and kept on the device, so a later run only
 * asks for what is new. Closed candles only. Pure Kotlin.
 */
object CandleHistory {
    const val MAX_REQUESTS = 80
    private var folder: File? = null

    fun init(dir: File) { folder = dir }

    suspend fun collect(
        target: Int, barMs: Long, nowMs: Long, cached: List<Kline>, source: CandlePageSource, pause: suspend () -> Unit = {}
    ): CandleHistoryResult {
        var requests = 0
        suspend fun fetch(end: Long?): List<Kline> {
            pause()
            requests++
            val rows = try { source.page(end) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            return rows.filter { it.t > 0L && it.t + barMs <= nowMs && (end == null || it.t < end) }
        }
        val newest = fetch(null)
        if (newest.isEmpty()) return CandleHistoryResult(cached.takeLast(target), requests, false)
        val bars = TreeMap<Long, Kline>()
        newest.forEach { bars[it.t] = it }
        val cachedEnd = cached.lastOrNull()?.t
        var joined = false
        // Saved bars are used only once the new pages reach them, so the series never has a hole in the middle.
        fun join() {
            if (joined || cachedEnd == null || bars.firstKey() > cachedEnd) return
            cached.forEach { if (!bars.containsKey(it.t)) bars[it.t] = it }
            joined = true
        }
        join()
        while (bars.size < target && requests < MAX_REQUESTS) {
            val older = fetch(bars.firstKey())
            if (older.isEmpty()) break
            older.forEach { bars[it.t] = it }
            join()
        }
        return CandleHistoryResult(bars.values.toList().takeLast(target), requests, true)
    }

    /** [collect] backed by the saved copy for [key]. */
    suspend fun load(
        key: String, target: Int, barMs: Long, nowMs: Long, source: CandlePageSource, pause: suspend () -> Unit = {}
    ): CandleHistoryResult {
        val result = collect(target, barMs, nowMs, read(key), source, pause)
        if (result.fresh) write(key, result.bars)
        return result
    }

    private fun fileFor(key: String): File? = folder?.let { File(it, key.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".csv") }

    internal fun read(key: String): List<Kline> = try {
        val f = fileFor(key)
        if (f == null || !f.isFile) emptyList() else f.readLines().mapNotNull { line ->
            val p = line.split(',')
            if (p.size != 6) return@mapNotNull null
            val t = p[0].toLongOrNull() ?: return@mapNotNull null
            val n = p.drop(1).map { it.toDoubleOrNull() ?: return@mapNotNull null }
            Kline(t, n[0], n[1], n[2], n[3], n[4])
        }.sortedBy { it.t }
    } catch (_: Exception) { emptyList() }

    internal fun write(key: String, bars: List<Kline>) {
        val f = fileFor(key) ?: return
        try {
            f.parentFile?.mkdirs()
            val temp = File(f.path + ".tmp")
            temp.writeText(bars.joinToString("") { "${it.t},${it.o},${it.h},${it.l},${it.c},${it.v}\n" })
            if (!temp.renameTo(f)) { f.delete(); temp.renameTo(f) }
        } catch (_: Exception) { /* the next run fetches again */ }
    }
}
