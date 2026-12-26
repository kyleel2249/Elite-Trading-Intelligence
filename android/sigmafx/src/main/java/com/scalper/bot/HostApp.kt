package com.scalper.bot

import android.content.Context
import android.content.Intent

/** The intent that opens whichever app hosts this module. */
fun hostLaunchIntent(context: Context): Intent =
    (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent().setPackage(context.packageName))
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
