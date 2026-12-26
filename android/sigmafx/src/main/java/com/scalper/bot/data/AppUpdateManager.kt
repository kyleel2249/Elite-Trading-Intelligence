package com.scalper.bot.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object AppUpdateManager {
    private const val RELEASE_API = "https://api.github.com/repos/kyleel2249/Sigmael-Auto-Trade/releases?per_page=10"
    private const val APK_ASSET = "Sigmael-Auto-Trade.apk"
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    /** Downloads the published release APK and verifies GitHub's SHA-256 digest when supplied. */
    fun downloadLatest(context: Context): File {
        val releaseRequest = Request.Builder()
            .url(RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "JP-SIGMA-FX-Android-Updater")
            .get().build()
        val releaseJson = http.newCall(releaseRequest).execute().use { response ->
            if (!response.isSuccessful) error("GitHub update check failed (HTTP ${response.code}).")
            response.body?.string() ?: error("GitHub returned an empty release response.")
        }
        val selectedRelease = newestRelease(JSONArray(releaseJson)) ?: error("No published app release is available yet.")
        // CI tags every release v1.1.<versionCode>, so an up-to-date app can say so without downloading the APK.
        val publishedBuild = buildNumber(selectedRelease.optString("tag_name"))
        val installedBuild = installedVersionCode(context)
        require(publishedBuild < 0 || publishedBuild > installedBuild) {
            "This app is already up to date (installed version code $installedBuild)."
        }
        val assets = selectedRelease.optJSONArray("assets") ?: error("The latest release has no APK assets.")
        var asset: JSONObject? = null
        for (i in 0 until assets.length()) {
            val candidate = assets.optJSONObject(i) ?: continue
            if (candidate.optString("name") == APK_ASSET || candidate.optString("name") == "app-release.apk") {
                asset = candidate
                break
            }
        }
        val apkAsset = asset ?: error("The latest release does not contain $APK_ASSET.")
        val downloadUrl = apkAsset.optString("browser_download_url")
        require(downloadUrl.startsWith("https://github.com/") || downloadUrl.startsWith("https://objects.githubusercontent.com/")) {
            "The release APK download URL is not trusted."
        }
        val response = http.newCall(
            Request.Builder().url(downloadUrl).header("User-Agent", "JP-SIGMA-FX-Android-Updater").get().build()
        ).execute()
        val bytes = response.use {
            if (!it.isSuccessful) error("APK download failed (HTTP ${it.code}).")
            it.body?.bytes() ?: error("The APK download was empty.")
        }
        require(bytes.size > 1024 * 1024) { "The downloaded file is too small to be a valid APK." }

        val expectedDigest = apkAsset.optString("digest").removePrefix("sha256:")
        if (expectedDigest.isNotBlank()) {
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            require(actual.equals(expectedDigest, ignoreCase = true)) { "APK integrity check failed. The file was not installed." }
        }

        val dir = File(context.cacheDir, "app-updates").apply { mkdirs() }
        val apk = File(dir, "sigmael-fx-update.apk")
        apk.writeBytes(bytes)
        val archiveInfo = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            ?: error("The downloaded file is not a readable Android package.")
        require(archiveInfo.packageName == context.packageName) {
            packageMismatchMessage(context.packageName, archiveInfo.packageName)
        }
        val newVersion = PackageInfoCompat.getLongVersionCode(archiveInfo)
        require(newVersion > installedBuild) {
            "This app is already up to date (installed version code $installedBuild)."
        }
        return apk
    }

    /** Run number from a release tag such as v1.1.1017, or -1 when the tag does not follow that form. */
    internal fun buildNumber(tag: String): Long = Regex("""^v\d+\.\d+\.(\d+)$""").find(tag)?.groupValues?.get(1)?.toLongOrNull() ?: -1L

    /** Highest-numbered published release. GitHub's list order follows commit dates, so the first entry can be older. */
    internal fun newestRelease(releases: JSONArray): JSONObject? =
        (0 until releases.length())
            .mapNotNull { releases.optJSONObject(it) }
            .filter { !it.optBoolean("draft", false) }
            .maxByOrNull { buildNumber(it.optString("tag_name")) }

    internal fun packageMismatchMessage(installed: String, published: String): String =
        "The update is app ID $published but this install is $installed. Android cannot update across app IDs. " +
            "Stop auto-trading here, install the new APK once from github.com/kyleel2249/Sigmael-Auto-Trade/releases, then uninstall this copy."

    private fun installedVersionCode(context: Context): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    fun requestInstallPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()) return true
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return false
    }

    fun install(context: Context, apk: File) {
        require(apk.exists() && apk.length() > 0) { "The update APK is missing." }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
