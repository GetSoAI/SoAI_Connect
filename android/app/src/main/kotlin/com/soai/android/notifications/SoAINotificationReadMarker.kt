// Authenticate and acknowledge a notification after page verification in notifications/SoAINotificationReadMarker.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.webkit.CookieManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.withResumed
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.network.HttpClientFactory
import com.soai.android.network.HttpClientRelease
import com.soai.android.network.ServerConnection
import com.soai.android.web.SoAISessionCookies
import com.soai.android.web.WebViewDataCleaner

internal object SoAINotificationReadMarker {
    suspend fun open(
        activity: AppCompatActivity,
        connection: ServerConnection,
        notificationId: String
    ): NotificationOpenResult {
        val prefs = AppPreferences.getInstance(activity)
        val cookies = CookieManager.getInstance()
        val credentials = SoAISessionCookies.current(connection.url, cookies)
        val rejected = NotificationOpenResult.Failed(R.string.page_error_authentication)
        val authentication = credentials?.authentication ?: return rejected
        fun current() = !prefs.incognitoMode && !WebViewDataCleaner.sessionCleanupInProgress &&
            prefs.connection() == connection && !activity.isFinishing && !activity.isDestroyed &&
            authentication == SoAISessionCookies.current(connection.url, cookies)?.authentication
        if (!current()) return rejected
        val client = HttpClientFactory.createPinnedRest(connection)
        val result = try {
            SoAINotificationApiClient(client, connection, credentials.header).openNotification(notificationId)
        } finally {
            HttpClientRelease.release(client)
        }
        return activity.withResumed { if (current()) result else rejected }
    }
}
