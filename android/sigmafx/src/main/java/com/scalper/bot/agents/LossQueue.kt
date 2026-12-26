package com.scalper.bot.agents

import java.io.File

data class PendingLoss(val symbol: String, val broker: String, val strategyId: String?, val tries: Int = 0, val entrySession: String = "UNKNOWN")

/** Losing trades the Critic is still working on. Persisted so rewriting continues across restarts and sessions. */
object LossQueue {
    const val MAX_TRIES = 12
    private const val CAP = 500
    private var file: File? = null
    private val items = ArrayList<PendingLoss>()

    @Synchronized
    fun init(f: File) {
        file = f
        items.clear()
        if (f.isFile) f.readLines().forEach { line ->
            val p = line.split('\t')
            val tries = p.getOrNull(3)?.toIntOrNull()
            if ((p.size == 4 || p.size == 5) && tries != null) items += PendingLoss(p[0], p[1], p[2].ifEmpty { null }, tries, p.getOrNull(4) ?: "UNKNOWN")
        }
    }

    @Synchronized fun size(): Int = items.size

    /** True while a loss of [strategyId] is still waiting for the Critic. */
    @Synchronized fun hasPending(strategyId: String?): Boolean = strategyId != null && items.any { it.strategyId == strategyId }

    @Synchronized
    fun add(loss: PendingLoss) {
        if (items.none { it.symbol == loss.symbol && it.broker == loss.broker && it.strategyId == loss.strategyId && it.entrySession == loss.entrySession }) items += loss
        while (items.size > CAP) items.removeAt(0)
        save()
    }

    @Synchronized fun take(): PendingLoss? = items.removeFirstOrNull().also { if (it != null) save() }

    /**
     * Puts an unsolved loss at the back of the queue. It is never retired, so rewriting continues on newer candles.
     * Returns false each time a round of [MAX_TRIES] reviews has ended without a passing rewrite.
     */
    @Synchronized
    fun retry(loss: PendingLoss): Boolean {
        val tries = loss.tries + 1
        add(loss.copy(tries = tries))
        return tries % MAX_TRIES != 0
    }

    private fun save() {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            f.writeText(items.joinToString("") { "${it.symbol}\t${it.broker}\t${it.strategyId.orEmpty()}\t${it.tries}\t${it.entrySession}\n" })
        } catch (_: Exception) { /* the in-memory queue still works this session */ }
    }
}
