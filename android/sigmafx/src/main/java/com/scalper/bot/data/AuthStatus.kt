package com.scalper.bot.data

/** Where the account stands right now. Pure data so it can be unit tested and observed from Compose. */
enum class AuthPhase { NOT_CONFIGURED, SIGNING_IN, SIGNED_IN, FAILED }

data class AuthStatus(
    val phase: AuthPhase = AuthPhase.SIGNING_IN,
    val uid: String? = null,
    val anonymous: Boolean = false,
    val email: String? = null,
    val message: String? = null,
    val retryInSeconds: Int? = null,
    /** True for the open-access session: no sign-in exists or is needed. */
    val local: Boolean = false
) {
    val isSignedIn: Boolean get() = phase == AuthPhase.SIGNED_IN

    /** One line for the always-visible account strip. */
    fun summary(): String = when {
        phase == AuthPhase.SIGNED_IN && local -> "Access: open · no sign-in required"
        else -> when (phase) {
            AuthPhase.NOT_CONFIGURED -> "Account: backend not configured"
            AuthPhase.SIGNING_IN -> "Account: signing in…"
            AuthPhase.SIGNED_IN ->
                if (anonymous) "Account: signed in anonymously · ${shortUid(uid)}"
                else "Account: ${email ?: "signed in"} · ${shortUid(uid)}"
            AuthPhase.FAILED ->
                "Account: sign-in failed · ${message ?: "unknown error"}" +
                    (retryInSeconds?.let { " · retrying automatically" } ?: "")
        }
    }

    companion object {
        fun shortUid(uid: String?): String = when {
            uid.isNullOrBlank() -> "no id"
            uid.length <= 10 -> uid
            else -> uid.take(6) + "…" + uid.takeLast(4)
        }
    }
}
