package com.scalper.bot.trading

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.BackendConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.random.Random

enum class BackendState { UNKNOWN, ONLINE, DEGRADED, OFFLINE }

data class BackendHealth(
    val state: BackendState = BackendState.UNKNOWN,
    val latencyMs: Long? = null,
    val lastOkAt: Long? = null,
    val lastCheckAt: Long? = null,
    val consecutiveFailures: Int = 0,
    val nextRetryMs: Long = 0L,
    val reconnects: Int = 0,
    val lastReconnectAt: Long? = null,
    val backendMode: String? = null,
    val detail: String = "Not checked yet",
    /** Why the backend cannot place Live orders, as reported by it; null when ready or not in Live mode. */
    val liveBlocker: String? = null,
    /** The backend reports that Bitget refuses its network, so it cannot place or read anything on the exchange. */
    val egressBlocked: Boolean = false,
    /** Open access: there is no sign-in or UID allowlist, so the caller is always authorized. Kept so existing callers keep working. */
    val liveUserAuthorized: Boolean = true,
    /** The local session identity captured with the latest successful health probe. */
    val liveAuthorizedUid: String? = null
) {
    /** True when orders may be sent to the backend. UNKNOWN counts as usable so a cold start is not blocked. */
    val usable: Boolean get() = state != BackendState.OFFLINE
}

/** What a single /api/health answer means. */
internal data class ProbeOutcome(
    val ok: Boolean, val mode: String?, val detail: String,
    val liveBlocker: String? = null, val egressBlocked: Boolean = false,
    val liveUserAuthorized: Boolean = true
)

/**
 * Classifies a raw /api/health answer. Our backend always answers JSON; an HTML 200 (a captive portal, or a static-site
 * fallback served because the Functions are not deployed) is infrastructure failing, so it is NOT healthy. This matches
 * how order responses are classified in [classifyBackendResponse].
 *
 * Open access: the backend's per-caller authorization flag is ignored. No account or UID allowlist stands between the
 * app and Live trading; only the server's own readiness (keys, mode, exchange connectivity) can block it.
 */
internal fun classifyProbe(code: Int, body: String): ProbeOutcome {
    if (code != 200) return ProbeOutcome(false, null, "HTTP $code")
    val j = try { JSONObject(body) } catch (_: Exception) { return ProbeOutcome(false, null, "Health endpoint did not return JSON") }
    if (j.has("ok") && !j.optBoolean("ok", true)) return ProbeOutcome(false, null, "Backend reports it is not ok")
    val mode = j.optString("tradingMode").takeIf { it.isNotEmpty() }
    val blocker = when {
        mode == "live" && j.has("liveExecutionReady") && !j.optBoolean("liveExecutionReady") ->
            j.optJSONArray("blockers")?.optString(0)?.takeIf { it.isNotEmpty() } ?: "The server reports its Live route is not ready."
        else -> null
    }
    return ProbeOutcome(true, mode, "", blocker?.take(200), j.optBoolean("bitgetEgressBlocked", false), true)
}

/** Un-jittered reconnect delay after [failures] consecutive failures: 2 s, 4 s ... capped at 64 s. */
internal fun backoffBaseMs(failures: Int): Long = 2_000L shl (failures - 1).coerceIn(0, 5)

/**
 * Probes /api/health on a schedule, classifies the backend as ONLINE / DEGRADED / OFFLINE, retries with jittered
 * exponential backoff while it is down and announces a reconnect so trades and positions can be re-synchronised.
 *
 * Reconnection triggers besides the timer: the device network changing or returning, the app coming back to the
 * foreground, a failed real request ([kick] / [reportFailure]) and the user's Retry button. Pooled HTTP connections are
 * dropped on network changes and on going offline so a dead keep-alive socket cannot poison the next attempt.
 */
object BackendHealthMonitor {
    private const val SLOW_MS = 2_500L
    private const val PROBE_TIMEOUT_MS = 6_000L
    private const val OFFLINE_AFTER_FAILURES = 2
    private const val MIN_GAP_MS = 1_000L
    private const val UNCONFIGURED_WAIT_MS = 60_000L
    private const val RESUME_RECHECK_MS = 5_000L

    private val _health = MutableStateFlow(BackendHealth())
    val health: StateFlow<BackendHealth> = _health.asStateFlow()

    @Volatile var onReconnect: (() -> Unit)? = null
    private var job: Job? = null
    private val kicker = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var netRegistered = false
    @Volatile private var resumeRegistered = false

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                probe()
                val wait = if (!BackendConfig.isConfigured) UNCONFIGURED_WAIT_MS else nextDelayMs(_health.value)
                _health.update { it.copy(nextRetryMs = wait) }
                withTimeoutOrNull(wait) { kicker.receive() }
                // A burst of kicks (many failing requests at once) must not turn into a probe storm.
                val gap = MIN_GAP_MS - (System.currentTimeMillis() - (_health.value.lastCheckAt ?: 0L))
                if (gap > 0) delay(gap)
            }
        }
    }

    /** Probe again right now (network came back, an order call failed, the user pressed retry). */
    fun kick() { kicker.trySend(Unit) }

    /** Listens for network changes and for the app returning to the foreground, and re-probes on both. Idempotent. */
    @Synchronized
    fun attachNetwork(context: Context) {
        val app = context.applicationContext
        if (!netRegistered) {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                try {
                    cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            // A new default network (Wi-Fi <-> mobile) invalidates pooled sockets.
                            ApiClient.resetConnections()
                            kick()
                        }

                        override fun onLost(network: Network) {
                            ApiClient.resetConnections()
                            kick()
                        }
                    })
                    netRegistered = true
                } catch (_: Exception) { /* OEM quirk or missing permission: the timer-based probe still runs */ }
            }
        }
        if (!resumeRegistered) {
            val application = app as? Application
            if (application != null) {
                application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(activity: Activity) {
                        // Timers are paused or delayed while the app is in the background (Doze), so check on return.
                        val last = _health.value.lastCheckAt
                        if (last == null || System.currentTimeMillis() - last > RESUME_RECHECK_MS) kick()
                    }
                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                    override fun onActivityStarted(activity: Activity) {}
                    override fun onActivityPaused(activity: Activity) {}
                    override fun onActivityStopped(activity: Activity) {}
                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                    override fun onActivityDestroyed(activity: Activity) {}
                })
                resumeRegistered = true
            }
        }
    }

    /** Called by the execution router when a real order request failed at network level, which is stronger evidence than a probe. */
    fun reportFailure(detail: String) {
        applyFailure(detail)
        kick()
    }

    suspend fun probe() {
        val now = System.currentTimeMillis()
        if (!BackendConfig.isConfigured) {
            _health.update { it.copy(state = BackendState.OFFLINE, lastCheckAt = now, detail = "Backend is not configured", consecutiveFailures = maxOf(it.consecutiveFailures, OFFLINE_AFTER_FAILURES)) }
            return
        }
        val t0 = System.nanoTime()
        try {
            // Bound the HTTP request well below the client's 15 s call timeout.
            val probe = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                val token = AuthRepository.idToken()
                ApiClient.get("/api/health", token) to AuthRepository.currentUserId
            }
            if (probe == null) {
                applyFailure("No answer within ${PROBE_TIMEOUT_MS / 1000} s")
                return
            }
            val (r, sessionUid) = probe
            val latency = (System.nanoTime() - t0) / 1_000_000L
            val outcome = classifyProbe(r.code, r.body)
            if (outcome.ok) applySuccess(
                latency, outcome.mode, outcome.liveBlocker, outcome.egressBlocked,
                true, sessionUid
            ) else applyFailure(outcome.detail)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            applyFailure(e.message ?: e.javaClass.simpleName)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    internal fun applySuccess(
        latency: Long, mode: String?, liveBlocker: String? = null,
        egressBlocked: Boolean = false, liveUserAuthorized: Boolean = true,
        authorizedUid: String? = null
    ) {
        val now = System.currentTimeMillis()
        var reconnected = false
        _health.update { prev ->
            reconnected = prev.state == BackendState.OFFLINE || prev.consecutiveFailures >= OFFLINE_AFTER_FAILURES
            val slow = latency >= SLOW_MS
            prev.copy(
                state = if (slow) BackendState.DEGRADED else BackendState.ONLINE,
                latencyMs = latency, lastOkAt = now, lastCheckAt = now, consecutiveFailures = 0,
                reconnects = prev.reconnects + if (reconnected) 1 else 0,
                lastReconnectAt = if (reconnected) now else prev.lastReconnectAt,
                backendMode = mode ?: prev.backendMode,
                liveBlocker = liveBlocker,
                egressBlocked = egressBlocked,
                // Open access: no per-caller authorization exists, so it is always granted.
                liveUserAuthorized = true,
                liveAuthorizedUid = authorizedUid,
                detail = if (slow) "Slow response (${latency} ms)" else "Healthy (${latency} ms)"
            )
        }
        if (reconnected) try { onReconnect?.invoke() } catch (_: Exception) { }
    }

    internal fun applyFailure(detail: String) {
        val now = System.currentTimeMillis()
        var wentOffline = false
        _health.update { prev ->
            val failures = prev.consecutiveFailures + 1
            wentOffline = failures == OFFLINE_AFTER_FAILURES
            prev.copy(
                state = if (failures >= OFFLINE_AFTER_FAILURES) BackendState.OFFLINE else BackendState.DEGRADED,
                lastCheckAt = now, consecutiveFailures = failures, detail = detail.take(120),
                // Never reuse a stale egress block after the backend becomes unreachable.
                egressBlocked = false,
                liveUserAuthorized = true,
                liveBlocker = "Backend health is unavailable; the backend route is paused until it answers."
            )
        }
        // Do not let the next attempt reuse a keep-alive socket that may be the very thing that died.
        if (wentOffline) ApiClient.resetConnections()
    }

    internal fun nextDelayMs(h: BackendHealth): Long = when (h.state) {
        BackendState.ONLINE -> 15_000L + Random.nextLong(0, 2_000)
        BackendState.DEGRADED, BackendState.UNKNOWN -> 6_000L
        BackendState.OFFLINE -> {
            val base = backoffBaseMs(h.consecutiveFailures)
            base + Random.nextLong(0, base / 5 + 1) // up to 20% jitter so many devices do not retry in lockstep
        }
    }

    internal fun resetForTest() {
        onReconnect = null
        _health.value = BackendHealth()
    }
}
