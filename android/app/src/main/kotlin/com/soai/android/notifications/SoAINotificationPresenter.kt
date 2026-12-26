// Android notification delivery and connection status presentation for notifications/SoAINotificationPresenter.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.soai.android.R
import com.soai.android.ui.MainActivity

object SoAINotificationPresenter {

    fun canPost(context: Context): Boolean {
        if (!notificationsPermissionGranted(context)) return false
        return SoAINotificationChannels.channelAllowed(context, SoAINotificationChannels.USER_CHANNEL_ID)
    }

    fun canRunListener(context: Context): Boolean {
        if (!notificationsPermissionGranted(context)) return false
        return SoAINotificationChannels.blockedChannel(context) == null
    }

    internal fun notificationsPermissionGranted(context: Context): Boolean {
        if (!SoAINotificationChannels.notificationsAllowed(context)) return false
        return runtimePermissionGranted(context)
    }

    internal fun runtimePermissionGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun buildForegroundNotification(context: Context, status: NotificationConnectionStatus) =
        NotificationCompat.Builder(context, SoAINotificationChannels.CONNECTION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(
                if (status == NotificationConnectionStatus.CONNECTED) R.string.android_notifications_foreground_title
                else R.string.android_notifications_connection_channel_name
            ))
            .setContentText(context.getString(when (status) {
                NotificationConnectionStatus.CONNECTING -> R.string.notifications_connecting
                NotificationConnectionStatus.CONNECTED -> R.string.android_notifications_foreground_text
                NotificationConnectionStatus.RECONNECTING -> R.string.notifications_reconnecting
                NotificationConnectionStatus.CATCHING_UP -> R.string.notifications_catching_up
                NotificationConnectionStatus.CATCH_UP_FAILED -> R.string.notifications_catch_up_failed
                NotificationConnectionStatus.IDENTITY_MISMATCH -> R.string.server_identity_mismatch
                NotificationConnectionStatus.CERTIFICATE_APPROVAL_REQUIRED -> R.string.notifications_certificate_required
                NotificationConnectionStatus.SIGN_IN_REQUIRED -> R.string.notifications_sign_in_required
                NotificationConnectionStatus.ACCESS_DENIED -> R.string.notifications_access_denied
            }))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(foregroundContentIntent(context, status))
            .build()

    fun show(context: Context, display: SoAINotificationDisplay): Boolean {
        if (!canPost(context)) return false
        val notification = NotificationCompat.Builder(context, SoAINotificationChannels.USER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(display.title)
            .setContentText(display.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(display.message))
            .setPriority(priority(display.type))
            .setAutoCancel(true)
            .setContentIntent(SoAINotificationDeepLinks.pendingIntent(context, display))
            .build()
        return post(context, display.id, display.id.hashCode(), notification)
    }

    internal fun post(context: Context, tag: String?, id: Int, notification: Notification): Boolean {
        return try {
            NotificationManagerCompat.from(context).notify(tag, id, notification)
            true
        } catch (_: SecurityException) {
            Log.w("SoAINotifications", "Android denied notification delivery")
            false
        }
    }

    fun cancel(context: Context, notificationId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId, notificationId.hashCode())
    }

    fun displayedIds(context: Context): Set<String> =
        NotificationManagerCompat.from(context).activeNotifications.mapNotNullTo(mutableSetOf()) { notification ->
            notification.tag?.takeIf { it.hashCode() == notification.id }
        }

    fun cancelDisplayed(context: Context) {
        displayedIds(context).forEach { cancel(context, it) }
    }

    fun cancelKnown(context: Context, notificationIds: Collection<String>) {
        if (notificationIds.isEmpty()) return
        val displayedIds = displayedIds(context)
        notificationIds.filter { notificationId -> notificationId in displayedIds }
            .forEach { notificationId -> cancel(context, notificationId) }
    }

    private fun priority(type: SoAINotificationType): Int {
        return when (type) {
            SoAINotificationType.ERROR -> NotificationCompat.PRIORITY_HIGH
            SoAINotificationType.WARNING -> NotificationCompat.PRIORITY_DEFAULT
            SoAINotificationType.SUCCESS -> NotificationCompat.PRIORITY_DEFAULT
            SoAINotificationType.INFO -> NotificationCompat.PRIORITY_DEFAULT
        }
    }

    private fun foregroundContentIntent(context: Context, status: NotificationConnectionStatus): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(REVIEW_CERTIFICATE, status == NotificationConnectionStatus.CERTIFICATE_APPROVAL_REQUIRED)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context,
            FOREGROUND_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal const val REVIEW_CERTIFICATE = "com.soai.android.extra.REVIEW_CERTIFICATE"
    private const val FOREGROUND_REQUEST_CODE = 4601
}
