package com.scalper.bot.trading

import java.util.Locale

/**
 * Plain-text minutes of one Day council decision: what each bot concluded on its own evidence, then how the weighted
 * council combined them. Used for the runner log, alerts and audit trails. Pure; it only formats what the decision holds.
 */
object DayCouncilMinutes {
    /** Multi-line minutes. [maxLineChars] keeps each bot line readable in logs and chat alerts. */
    fun of(d: DeptDecision, maxLineChars: Int = 400): String {
        val c = d.council ?: return d.note
        val head = if (d.signal != null) "Day council: ${c.outcome}" else "Day council: no entry. ${c.outcome}"
        val arithmetic = "Weighted score long ${f(c.longScore)} / short ${f(c.shortScore)}; support ${f(c.supportWeight)}w" +
            (if (c.supporters.isNotEmpty()) " (${c.supporters.joinToString()})" else "") +
            "; dissent ${f(c.opposeWeight)}w" + (if (c.dissenters.isNotEmpty()) " (${c.dissenters.joinToString()})" else "")
        val bots = d.botAssessments.joinToString("\n") { a ->
            val line = "${a.displayName} ${a.status}: ${a.detail}"
            if (line.length <= maxLineChars) line else line.take(maxLineChars - 1) + "…"
        }
        return listOf(head, arithmetic, bots).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun f(v: Double) = String.format(Locale.US, "%.2f", v)
}
