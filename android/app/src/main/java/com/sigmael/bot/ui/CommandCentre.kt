package com.sigmael.bot.ui

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.sigmael.bot.BuildConfig

/** Live web command centre, so the app shows the same positions, orders, agents and PnL as the site. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CommandCentre(modifier: Modifier = Modifier, path: String = "/terminal?view=command") {
    val url = BuildConfig.WEB_APP_URL.trimEnd('/') + path
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // Without a chrome client, window.confirm() returns false and Close/Stop would do nothing.
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.url.host != Uri.parse(BuildConfig.WEB_APP_URL).host
                }
                // A WebView ignores downloads unless the app hands them to the system, with the session cookie.
                setDownloadListener { link, _, disposition, mime, _ ->
                    val uri = Uri.parse(link)
                    if (uri.host == Uri.parse(BuildConfig.WEB_APP_URL).host && uri.scheme == "https") {
                        val name = URLUtil.guessFileName(link, disposition, mime)
                        val request = DownloadManager.Request(uri).setTitle(name).setMimeType(mime)
                            .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(link).orEmpty())
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        if (Build.VERSION.SDK_INT >= 29) request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                        else request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, name)
                        context.getSystemService(DownloadManager::class.java).enqueue(request)
                        Toast.makeText(context, "Downloading $name", Toast.LENGTH_SHORT).show()
                    }
                }
                loadUrl(url)
            }
        },
        onRelease = { it.destroy() },
    )
}
