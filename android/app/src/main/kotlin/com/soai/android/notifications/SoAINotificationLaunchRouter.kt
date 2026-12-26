// Single-use notification launch routing for notifications/SoAINotificationLaunchRouter.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.network.ServerConnection
import com.soai.android.network.ServerOrigin
import com.soai.android.web.WebPageFailure
import com.soai.android.notifications.SoAINotificationDeepLinks.Destination

internal class SoAINotificationLaunchRouter(
    private val activity: AppCompatActivity,
    private val openExternalUrl: (Uri) -> Unit
) {
    private data class Launch(val id: String, val server: String?, val instance: String?)

    private var pending: Launch? = null
    val hasPending: Boolean get() = pending != null

    fun saveState(outState: Bundle) {
        outState.putBoolean(CONSUMED, !hasPending)
        pending?.let { launch ->
            outState.putString(SoAINotificationDeepLinks.EXTRA_NOTIFICATION_ID, launch.id)
            outState.putString(SoAINotificationDeepLinks.EXTRA_SERVER, launch.server)
            outState.putString(SoAINotificationDeepLinks.EXTRA_INSTANCE, launch.instance)
        }
    }

    fun restoreState(savedState: Bundle?, intent: Intent?) {
        if (isAlreadyConsumed(savedState?.getBoolean(CONSUMED), intent?.flags ?: 0)) return
        val extras = if (savedState?.containsKey(SoAINotificationDeepLinks.EXTRA_NOTIFICATION_ID) == true) {
            savedState
        } else intent?.extras
        readLaunch(extras)
    }

    fun readLaunch(extras: Bundle?) {
        if (extras == null) return
        val id = extras.getString(SoAINotificationDeepLinks.EXTRA_NOTIFICATION_ID)?.let(::normalizedNotificationId) ?: return
        pending = Launch(id, extras.getString(SoAINotificationDeepLinks.EXTRA_SERVER),
            extras.getString(SoAINotificationDeepLinks.EXTRA_INSTANCE))
    }

    fun cancel() {
        pending = null
    }

    suspend fun consumeRoute(
        server: ServerConnection,
        onFailure: (NotificationOpenResult.Failed) -> Unit
    ): String? {
        val launch = pending ?: return null
        val prefs = AppPreferences.getInstance(activity)
        if (prefs.incognitoMode || !matchesServer(server.url, server.instanceId, launch.server,
                launch.instance, prefs.notificationBaselineServerUrl)
        ) {
            cancel()
            return null
        }
        val result = SoAINotificationReadMarker.open(activity, server, launch.id)
        if (pending !== launch) return null
        val link = when (result) {
            is NotificationOpenResult.Failed -> {
                if (!WebPageFailure.isRecoverable(result.message) && result.message != R.string.page_error_certificate) cancel()
                onFailure(result)
                return null
            }
            is NotificationOpenResult.Opened -> result.record.link
        }
        cancel()
        SoAINotificationPresenter.cancel(activity, launch.id)
        return when (val destination = SoAINotificationDeepLinks.destination(link ?: return null)) {
            is Destination.Route -> destination.value
            is Destination.External -> {
                openExternalUrl(destination.url.toUri())
                null
            }
            null -> {
                onFailure(NotificationOpenResult.Failed(R.string.error_opening_link))
                null
            }
        }
    }

    companion object {
        private const val CONSUMED = "notification_launch_consumed"

        internal fun matchesServer(
            url: String, instanceId: String, launchUrl: String?, launchId: String?, baselineUrl: String?
        ): Boolean {
            if (launchUrl == null && launchId == null) return url == baselineUrl
            val origin = ServerOrigin.normalize(url) ?: return false
            return launchUrl != null && ServerOrigin.normalize(launchUrl) == origin && launchId == instanceId
        }

        internal fun isAlreadyConsumed(savedConsumed: Boolean?, intentFlags: Int): Boolean {
            return savedConsumed ?: (intentFlags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)
        }
    }
}
