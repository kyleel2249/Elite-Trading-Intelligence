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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.sigmael.bot.BuildConfig

/** Live web command centre, so the app shows the same positions, orders, agents and PnL as the site. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CommandCentre(
    modifier: Modifier = Modifier,
    path: String = "/terminal?view=command",
    tab: String? = null,
    onTab: (String) -> Unit = {},
) {
    // With a tab, the app draws the tab bar and the page hides its own.
    val url = BuildConfig.WEB_APP_URL.trimEnd('/') + path + (tab?.let { "&app=1&tab=$it" } ?: "")
    val currentOnTab by rememberUpdatedState(onTab)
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

                    // A tap on a tab while the page was still loading is applied here.
                    override fun onPageFinished(view: WebView, url: String) = showTab(view)

                    // The page can switch tabs itself (for example to pending orders); keep the app's bar in step.
                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        val shown = Uri.parse(url).takeIf { it.isHierarchical }?.getQueryParameter("tab") ?: return
                        if (view.tag != null && shown != view.tag) {
                            view.tag = shown
                            currentOnTab(shown)
                        }
                    }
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
                tag = tab
                loadUrl(url)
            }
        },
        update = { view ->
            if (tab != null && view.tag != tab) {
                view.tag = tab
                showTab(view)
            }
        },
        onRelease = { it.destroy() },
    )
}

private fun showTab(view: WebView) {
    val tab = view.tag as? String ?: return
    if (tab.all { it.isLetter() }) view.evaluateJavascript("window.etiTradeTab&&window.etiTradeTab('$tab')", null)
}
