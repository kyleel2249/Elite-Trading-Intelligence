package com.sigmael.bot

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var status: TextView
    private val appUrl = BuildConfig.WEB_APP_URL.trimEnd('/')
    private val pages = listOf("Home" to "/", "Trade" to "/terminal", "Agents" to "/agents", "Reports" to "/daily", "Command" to "/jarvis")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FirebaseApp.initializeApp(this)
        FirebaseAnalytics.getInstance(this).logEvent(FirebaseAnalytics.Event.APP_OPEN, Bundle().apply {
            putString(FirebaseAnalytics.Param.SOURCE, "sigmael_android")
        })
        FirebaseAuth.getInstance()
        FirebaseFirestore.getInstance()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF07111F.toInt()) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(12, 8, 12, 8) }
        header.addView(TextView(this).apply { text = "SIGMAEL"; textSize = 17f; setTextColor(0xFFFFFFFF.toInt()); setPadding(4, 8, 8, 8) })
        status = TextView(this).apply { text = "Connected app"; textSize = 11f; setTextColor(0xFF9DB2C9.toInt()) }
        header.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply {
            text = "Check update"; textSize = 11f
            setOnClickListener {
                status.text = "Opening latest release…"
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/kyleel2249/Elite-Trading-Intelligence/releases/latest"))) }
                catch (_: Exception) { Toast.makeText(this@MainActivity, "Could not open release page", Toast.LENGTH_SHORT).show() }
            }
        })
        root.addView(header)

        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.loadsImagesAutomatically = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                return Uri.parse(url).host != Uri.parse(appUrl).host
            }
        }
        webView.webChromeClient = WebChromeClient()
        root.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(3, 4, 3, 4); setBackgroundColor(0xFF101E30.toInt()) }
        pages.forEach { (label, path) ->
            nav.addView(Button(this).apply {
                text = label; textSize = 10f; isAllCaps = false; setPadding(2, 5, 2, 5)
                setOnClickListener { webView.loadUrl(appUrl + path) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
        if (savedInstanceState == null) webView.loadUrl(appUrl + "/") else webView.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::webView.isInitialized) webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
