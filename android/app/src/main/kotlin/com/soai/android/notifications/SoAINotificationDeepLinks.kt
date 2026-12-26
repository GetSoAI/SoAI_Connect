// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.soai.android.data.AppPreferences
import com.soai.android.ui.MainActivity
import java.net.URLEncoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object SoAINotificationDeepLinks {
    const val EXTRA_SERVER = "com.soai.android.extra.SERVER"
    const val EXTRA_INSTANCE = "com.soai.android.extra.INSTANCE"
    const val EXTRA_NOTIFICATION_ID = "com.soai.android.extra.NOTIFICATION_ID"

    fun pendingIntent(context: Context, display: SoAINotificationDisplay): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            data = Uri.Builder()
                .scheme(INTERNAL_SCHEME)
                .authority(INTERNAL_AUTHORITY)
                .appendPath(display.id)
                .build()
            val prefs = AppPreferences.getInstance(context)
            putExtra(EXTRA_SERVER, prefs.serverUrl)
            putExtra(EXTRA_INSTANCE, prefs.serverInstanceId)
            putExtra(EXTRA_NOTIFICATION_ID, display.id)
        }
        return PendingIntent.getActivity(
            context,
            display.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal sealed interface Destination {
        data class Route(val value: String) : Destination
        data class External(val url: String) : Destination
    }

    internal fun destination(link: SoAINotificationLink): Destination? {
        val value = link.value
        return when (link.type) {
            "conversation" -> Destination.Route("chat/conversation/${encodeSegment(value)}")
            "automation_run" -> Destination.Route("automation?run_id=${encodeQuery(value)}")
            "url" -> {
                if (value.any { it.isWhitespace() } || '\\' in value || value.startsWith("//")) return null
                val address = value.toHttpUrlOrNull()
                if (address != null) {
                    if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) return null
                    if (address.username.isNotEmpty() || address.password.isNotEmpty()) return null
                    Destination.External(address.toString())
                } else {
                    val route = value.removePrefix("#")
                    if (route.isBlank() || route.startsWith("//") || SCHEME.containsMatchIn(route)) return null
                    Destination.Route(route)
                }
            }
            else -> null
        }
    }

    private fun encodeSegment(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun encodeQuery(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private const val INTERNAL_SCHEME = "soai-connect"
    private const val INTERNAL_AUTHORITY = "notification"
}
