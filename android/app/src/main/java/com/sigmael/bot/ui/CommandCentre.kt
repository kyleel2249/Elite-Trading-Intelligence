package com.sigmael.bot.ui

import android.annotation.SuppressLint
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
                loadUrl(url)
            }
        },
        onRelease = { it.destroy() },
    )
}
