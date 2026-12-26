// Notification listener lifecycle requests for notifications/SoAINotificationServiceController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.soai.android.data.AppPreferences
import com.soai.android.web.SoAISessionCookies
import com.soai.android.web.WebViewDataCleaner

object SoAINotificationServiceController {

    internal fun listenerCredentials(context: Context, prefs: AppPreferences, serverUrl: String): SoAISessionCookies.Credentials? {
        if (WebViewDataCleaner.sessionCleanupInProgress || !prefs.androidNotificationsEnabled || prefs.incognitoMode ||
            prefs.serverUrl != serverUrl || !SoAINotificationPresenter.canRunListener(context)
        ) return null
        return SoAISessionCookies.current(serverUrl)
    }

    fun sync(context: Context) {
        val prefs = AppPreferences.getInstance(context)
        val server = prefs.connection()
        if (server != null && listenerCredentials(context, prefs, server.url)?.authentication != null) {
            start(context)
        } else {
            stop(context)
        }
    }

    fun restart(context: Context) {
        stop(context)
        sync(context)
    }

    fun start(context: Context) {
        val intent = Intent(context, SoAINotificationListenerService::class.java)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Android rejected SoAI notification listener start", exception)
        }
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, SoAINotificationListenerService::class.java))
    }

    private const val TAG = "SoAINotificationCtl"
}
