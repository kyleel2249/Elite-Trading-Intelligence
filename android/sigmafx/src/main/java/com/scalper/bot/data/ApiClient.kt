package com.scalper.bot.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class HttpResult(val code: Int, val body: String)

object ApiClient {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * Closes idle keep-alive sockets. Called when the device network changes or the backend is declared offline so the
     * next attempt opens a fresh connection instead of reusing one that died silently. In-flight calls are not touched.
     */
    fun resetConnections() {
        try { client.connectionPool.evictAll() } catch (_: Exception) { /* best effort */ }
    }

    suspend fun get(path: String, bearer: String? = null): HttpResult =
        execute(Request.Builder().url(BackendConfig.baseUrl + path).apply {
            if (bearer != null) header("Authorization", "Bearer $bearer")
        }.get().build())

    /** Absolute-URL GET for public, unauthenticated exchange endpoints (no backend, no credentials). */
    suspend fun getUrl(url: String): HttpResult = execute(Request.Builder().url(url).get().build())

    suspend fun postJson(path: String, json: String, bearer: String? = null): HttpResult =
        execute(Request.Builder().url(BackendConfig.baseUrl + path).apply {
            if (bearer != null) header("Authorization", "Bearer $bearer")
        }.post(json.toRequestBody("application/json".toMediaType())).build())

    /**
     * Absolute-URL request with caller-supplied headers, used for signed direct-exchange calls. GET ignores [body];
     * every other method sends it as JSON. The exchange signature is computed over the exact [body] string passed here.
     */
    suspend fun send(method: String, url: String, headers: Map<String, String> = emptyMap(), body: String? = null): HttpResult {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (method.equals("GET", ignoreCase = true)) builder.get()
        else builder.method(method.uppercase(), (body ?: "").toRequestBody("application/json".toMediaType()))
        return execute(builder.build())
    }

    private suspend fun execute(request: Request): HttpResult = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    if (cont.isActive) cont.resume(HttpResult(r.code, r.body?.string().orEmpty()))
                }
            }
        })
    }
}
