package com.sigmael.bot.domain

/** Which copy of the Bitget keys changed since the two were last in step. */
object KeyMirror {
    enum class Action { NONE, TO_PHONE, TO_VAULT }

    /** [vault], [phone] and [last] are fingerprints of each copy; null means no keys are saved there. */
    fun decide(vault: String?, phone: String?, last: String?): Action = when {
        vault == phone -> Action.NONE
        vault != last -> Action.TO_PHONE
        else -> Action.TO_VAULT
    }
}
