package com.scalper.bot.data

import com.scalper.bot.BuildConfig

/** Where the Cloudflare Pages Functions backend lives. Live execution requires a configured HTTPS URL. */
object BackendConfig {
    val baseUrl: String get() = BuildConfig.BACKEND_BASE_URL.trim().trimEnd('/')
    val isConfigured: Boolean get() = baseUrl.startsWith("https://")
}
