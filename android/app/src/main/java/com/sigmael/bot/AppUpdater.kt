package com.sigmael.bot

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

private const val RELEASES = "https://api.github.com/repos/kyleel2249/Sigmael-Auto-Trade/releases?per_page=20"

private class Release(val code: Int, val name: String, val url: String, val size: Long, val digest: String)

private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 15_000
    readTimeout = 30_000
    setRequestProperty("User-Agent", "Sigmael-Android")
    if (responseCode != 200) throw IllegalStateException("server returned $responseCode")
}

private fun latest(): Release? {
    val list = JSONArray(open(RELEASES).inputStream.bufferedReader().use { it.readText() })
    return (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { r ->
        val tag = r.getString("tag_name")
        val code = tag.substringAfterLast('.').toIntOrNull()
        if (r.optBoolean("draft") || r.optBoolean("prerelease") || !tag.startsWith("android-v") || code == null) return@mapNotNull null
        val assets = r.getJSONArray("assets")
        (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") }
            ?.let { Release(code, tag.removePrefix("android-v"), it.getString("browser_download_url"), it.getLong("size"), it.optString("digest")) }
    }.maxByOrNull { it.code }
}

private fun download(release: Release, file: File, progress: (Int) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    var total = 0L
    open(release.url).inputStream.use { input ->
        file.outputStream().use { output ->
            val buffer = ByteArray(65_536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                output.write(buffer, 0, n)
                hash.update(buffer, 0, n)
                total += n
                if (release.size > 0) progress((total * 100 / release.size).toInt())
            }
        }
    }
    check(total == release.size) { "download incomplete" }
    val sha = "sha256:" + hash.digest().joinToString("") { "%02x".format(it) }
    check(!release.digest.startsWith("sha256:") || release.digest == sha) { "file check failed" }
}

private fun install(context: Context, file: File) {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setAppPackageName(context.packageName)
    val id = installer.createSession(params)
    installer.openSession(id).use { session ->
        session.openWrite("update.apk", 0, file.length()).use { out ->
            file.inputStream().use { it.copyTo(out) }
            session.fsync(out)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        session.commit(PendingIntent.getBroadcast(context, id, Intent(context, InstallReceiver::class.java), flags).intentSender)
    }
}

/** Checks, downloads and installs the newest signed APK without leaving the app. Android still asks the user to confirm. */
suspend fun updateApp(context: Context, label: (String) -> Unit) {
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    if (!context.packageManager.canRequestPackageInstalls()) {
        toast("Allow installs from Sigmael, then tap Update again")
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)))
        return
    }
    try {
        label("Checking")
        val release = withContext(Dispatchers.IO) { latest() }
        if (release == null || release.code <= BuildConfig.VERSION_CODE) {
            toast("You're on the latest version (" + BuildConfig.VERSION_NAME + ")")
            return
        }
        val file = File(context.cacheDir, "update.apk")
        var shown = -1
        withContext(Dispatchers.IO) {
            download(release, file) { p -> if (p != shown) { shown = p; Handler(Looper.getMainLooper()).post { label("$p%") } } }
        }
        label("Installing")
        withContext(Dispatchers.IO) { install(context, file) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        toast("Update failed: " + (e.message ?: "unknown error"))
    } finally {
        Handler(Looper.getMainLooper()).post { label("Update") }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Toast.makeText(context, "Install failed ($status): " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show()
        }
    }
}
