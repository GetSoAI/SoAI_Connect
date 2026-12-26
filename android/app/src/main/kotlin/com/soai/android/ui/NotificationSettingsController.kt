// Notification preferences and Android permission/settings recovery for ui/NotificationSettingsController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivitySettingsBinding
import com.soai.android.notifications.SoAINotificationChannels
import com.soai.android.notifications.SoAINotificationPresenter
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.SoAISessionCookies

internal class NotificationSettingsController(
    private val activity: SettingsActivity,
    private val binding: ActivitySettingsBinding,
    private val prefs: AppPreferences,
    private val dialogs: LifecycleDialogRegistry,
    private val showMessage: (String) -> Unit,
    private val requestPermission: () -> Unit
) {
    fun bind() {
        binding.androidNotificationsSwitch.setOnCheckedChangeListener(null)
        binding.androidNotificationsSwitch.isEnabled = !prefs.incognitoMode
        binding.androidNotificationsSwitch.isChecked = prefs.androidNotificationsEnabled && !prefs.incognitoMode
        binding.androidNotificationsSwitch.setOnCheckedChangeListener { _, enabled ->
            if (enabled && !SoAINotificationPresenter.runtimePermissionGranted(activity)) requestPermission()
            else setEnabled(enabled)
        }
        refresh()
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted && !prefs.incognitoMode) setEnabled(true)
        else {
            bind()
            if (!granted) showMessage(activity.getString(R.string.notifications_blocked_settings))
        }
    }

    fun refresh() {
        val blockedChannel = SoAINotificationChannels.blockedChannel(activity)
        val androidBlocked = !SoAINotificationPresenter.notificationsPermissionGranted(activity)
        val serverUrl = prefs.connection()?.url
        val authenticated = serverUrl != null && SoAISessionCookies.current(serverUrl)?.authentication != null
        binding.androidNotificationsDescription.text = when {
            prefs.incognitoMode -> activity.getString(R.string.incognito_mode)
            androidBlocked -> activity.getString(R.string.notifications_blocked_settings)
            blockedChannel != null -> {
                val channelTitle = if (blockedChannel == SoAINotificationChannels.CONNECTION_CHANNEL_ID) {
                    R.string.android_notifications_connection_channel_name
                } else R.string.android_notifications_channel_name
                activity.getString(channelTitle) + "\n" + activity.getString(R.string.notifications_blocked_settings)
            }
            prefs.androidNotificationsEnabled && !authenticated -> activity.getString(R.string.notifications_sign_in_required)
            prefs.androidNotificationsEnabled && prefs.notificationSeenIds == null -> activity.getString(R.string.notifications_catch_up_failed)
            else -> activity.getString(R.string.android_notifications_description)
        }
        binding.androidNotificationsDescription.setOnClickListener {
            val intent = if (!androidBlocked && blockedChannel != null) {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, blockedChannel)
            } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            openSettings(intent)
        }
        SoAINotificationServiceController.sync(activity)
    }

    private fun setEnabled(enabled: Boolean) {
        if (prefs.incognitoMode) {
            bind()
            return
        }
        if (prefs.androidNotificationsEnabled != enabled) {
            if (!enabled) SoAINotificationPresenter.cancelDisplayed(activity)
            prefs.clearNativeNotificationState()
            prefs.androidNotificationsEnabled = enabled
        }
        bind()
        if (!enabled) return
        dialogs.show(MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.android_notifications_background_title)
            .setMessage(R.string.android_notifications_background_message)
            .setPositiveButton(R.string.settings_title) { _, _ ->
                openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            .setNegativeButton(R.string.ok, null))
    }

    private fun openSettings(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: SecurityException) {
            showMessage(activity.getString(R.string.permission_denied))
        } catch (_: ActivityNotFoundException) {
            AppNavigation.openAppDetails(activity) { error -> showMessage(activity.getString(error)) }
        }
    }
}
