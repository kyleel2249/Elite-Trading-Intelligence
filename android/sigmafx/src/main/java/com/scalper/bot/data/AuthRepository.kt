package com.scalper.bot.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Open-access session. The app needs no sign-in: there is always one local session, so every order, sync and
 * backend call can proceed without any sign-in or account.
 *
 * The public API is unchanged so every caller keeps working. [idToken] returns a fixed local token; the backend does not
 * treat it as a credential and runs the request as its configured operator identity (DEFAULT_USER_ID).
 */
object AuthRepository {
    /** Not a credential. Sent only so callers that need a non-empty bearer value keep working. */
    const val LOCAL_SESSION_TOKEN = "open-access"

    /** Matches the backend's default operator identity when DEFAULT_USER_ID is not set. */
    const val LOCAL_UID = "operator"

    @Volatile private var appContext: Context? = null

    private val _status = MutableStateFlow(openStatus())

    /** Observable account state. Always signed in: nothing here can fail or wait. */
    val status: StateFlow<AuthStatus> = _status.asStateFlow()

    private fun openStatus() = AuthStatus(AuthPhase.SIGNED_IN, uid = LOCAL_UID, anonymous = false, email = null, local = true)

    fun init(context: Context) {
        appContext = context.applicationContext
        _status.value = openStatus()
    }

    val currentUserId: String? get() = LOCAL_UID

    /** Nothing to retry: the session is always open. */
    fun retryNow() {
        _status.value = openStatus()
    }

    /** Kept for compatibility with any sign-in form. Credentials are not needed or checked; the open session is returned. */
    suspend fun signInWithEmail(email: String, password: String): Result<String> = Result.success(LOCAL_UID)

    fun ensureSignedIn(onDone: (Result<String>) -> Unit = {}) {
        _status.value = openStatus()
        onDone(Result.success(LOCAL_UID))
    }

    /** There is nothing to sign out of; the session stays open so the app never stops trading. */
    fun signOut() {
        _status.value = openStatus()
    }

    /** Always available, so callers never refuse an order for lack of a sign-in. */
    suspend fun idToken(): String? = LOCAL_SESSION_TOKEN
}
