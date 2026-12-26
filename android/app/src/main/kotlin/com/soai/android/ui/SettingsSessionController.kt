// Device identity updates and session revocation from settings for ui/SettingsSessionController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.util.Log
import android.webkit.CookieManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.withResumed
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivitySettingsBinding
import com.soai.android.network.HttpClientFactory
import com.soai.android.network.verify
import com.soai.android.network.HttpClientRelease
import com.soai.android.network.LocalNetworkAccess
import com.soai.android.network.SoAISessionApi
import com.soai.android.network.ServerIdentityException
import com.soai.android.network.SessionActionResult
import com.soai.android.network.SessionState
import com.soai.android.notifications.SoAINotificationPresenter
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.AndroidDeviceIdentity
import com.soai.android.web.AndroidDeviceIdentityCookie
import com.soai.android.web.SoAISessionCookies
import com.soai.android.web.WebViewDataCleaner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

internal class SettingsSessionController(
    private val activity: SettingsActivity,
    private val binding: ActivitySettingsBinding,
    private val prefs: AppPreferences,
    private val dialogs: LifecycleDialogRegistry,
    private val localNetworkPermission: LocalNetworkPermission,
    private val showMessage: (String) -> Unit
) {
    private val cookies = CookieManager.getInstance()
    private var operation: Job? = null
    private val retained = ViewModelProvider(activity)[SettingsSessionViewModel::class.java]
    val busy: Boolean get() = operation?.isActive == true || retained.pending != null
    private val blockBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = Unit
    }

    init {
        activity.onBackPressedDispatcher.addCallback(activity, blockBack)
    }

    fun initialize() {
        binding.deviceNameInput.filters = arrayOf(android.text.InputFilter { source, start, end, destination, from, to ->
            val remaining = AndroidDeviceIdentity.MAX_LABEL_LENGTH - Character.codePointCount(destination, 0, from) -
                Character.codePointCount(destination, to, destination.length)
            when {
                remaining <= 0 -> ""
                Character.codePointCount(source, start, end) <= remaining -> null
                else -> source.subSequence(start, Character.offsetByCodePoints(source, start, remaining))
            }
        })
        binding.deviceNameInput.setText(prefs.deviceLabel)
        binding.saveDeviceNameButton.setOnClickListener { saveDeviceName() }
        binding.logoutButton.setOnClickListener { confirmLogout() }
        retained.pending?.let(::observe)
    }

    private fun setBusy(busy: Boolean) {
        blockBack.isEnabled = busy
        binding.deviceNameInput.isEnabled = !busy
        binding.saveDeviceNameButton.isEnabled = !busy
        binding.logoutButton.isEnabled = !busy
        binding.changeServerButton.isEnabled = !busy
        binding.resetTrustedCertButton.isEnabled = !busy
        binding.incognitoSwitch.isEnabled = !busy && !WebViewDataCleaner.sessionCleanupInProgress
    }

    private fun saveDeviceName() {
        val label = AndroidDeviceIdentity.normalizeLabel(
            binding.deviceNameInput.text?.toString().orEmpty()
        )
        if (label.isEmpty()) {
            binding.deviceNameLayout.error = activity.getString(R.string.device_name_required)
            return
        }
        binding.deviceNameLayout.error = null
        runSessionAction(label)
    }

    private fun confirmLogout() {
        dialogs.confirm(R.string.logout, R.string.logout_confirm, R.string.logout) { runSessionAction() }
    }

    private fun runSessionAction(label: String? = null) {
        if (busy || WebViewDataCleaner.sessionCleanupInProgress) return
        val request = SettingsSessionRequest(prefs, cookies, label)
        operation = activity.lifecycleScope.launch {
            setBusy(true)
            try {
                val server = request.server
                if (server != null && request.authenticated) {
                    val blocked = withContext(Dispatchers.IO) { LocalNetworkAccess.serverBlocked(activity, server.url) }
                    if (!request.current() || activity.isFinishing) return@launch
                    if (blocked && !localNetworkPermission.request()) {
                        if (request.current()) localNetworkPermission.showDenied(binding.root)
                        return@launch
                    }
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                val retry = retained.requiresReconciliation(label)
                retained.submit(label, request::current) { request.execute(retry) }?.let(::observe)
            } finally {
                if (retained.pending == null) setBusy(false)
            }
        }
    }

    private fun observe(action: SettingsSessionViewModel.Operation) {
        setBusy(true)
        activity.lifecycleScope.launch {
            val result = action.result.await()
            activity.withResumed {
                if (activity.isFinishing || activity.isDestroyed) return@withResumed
                val current = retained.consume(action, result)
                setBusy(retained.pending != null)
                if (!current) return@withResumed
                when (result) {
                    SessionActionResult.Success -> {
                        if (action.label == null) clearLocalSession()
                        else {
                            binding.deviceNameInput.setText(prefs.deviceLabel)
                            showMessage(activity.getString(R.string.device_name_saved))
                        }
                    }
                    is SessionActionResult.Failure -> {
                        val message = describeFailure(result)
                        if (action.label == null) showLogoutFailure(message, action.current)
                        else showMessage(message)
                    }
                }
            }
        }
    }

    private fun describeFailure(failure: SessionActionResult.Failure): String {
        val message = activity.getString(failure.messageResource)
        return failure.traceId?.let { "$message\n$it" } ?: message
    }

    private fun showLogoutFailure(cause: String, current: () -> Boolean) {
        if (activity.isDestroyed || activity.isFinishing) return
        dialogs.show(
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.logout_failed_title)
                .setMessage(listOfNotNull(cause, activity.getString(R.string.logout_failed_message)).joinToString("\n\n"))
                .setPositiveButton(R.string.retry) { _, _ -> if (current()) runSessionAction() }
                .setNegativeButton(R.string.clear_locally) { _, _ -> if (current()) confirmLocalClear(current) }
                .setNeutralButton(R.string.cancel, null)
        )
    }

    private fun confirmLocalClear(current: () -> Boolean) {
        dialogs.confirm(R.string.clear_locally, R.string.clear_locally_warning, R.string.clear_locally) {
            if (current()) clearLocalSession()
        }
    }

    private fun clearLocalSession() {
        SoAINotificationPresenter.cancelDisplayed(activity)
        SoAINotificationServiceController.stop(activity)
        prefs.clearNativeNotificationState()
        WebViewDataCleaner.clearSessionData()
        activity.returnAfterCleanup()
    }
}

private class SettingsSessionRequest(
    private val prefs: AppPreferences,
    private val cookies: CookieManager,
    private val label: String?
) {
    val server = prefs.connection()
    private val savedUrl = prefs.serverUrl
    private val savedInstance = prefs.serverInstanceId
    private val invalidPin = prefs.hasInvalidSavedPin()
    private val incognito = prefs.incognitoMode
    private fun credentials() = server?.let { SoAISessionCookies.current(it.url, cookies) }
    private val original = credentials()
    val authenticated = original?.authentication != null

    fun current(): Boolean {
        if (WebViewDataCleaner.sessionCleanupInProgress || prefs.incognitoMode != incognito ||
            prefs.serverUrl != savedUrl || prefs.serverInstanceId != savedInstance ||
            prefs.connection() != server || prefs.hasInvalidSavedPin() != invalidPin
        ) return false
        val latest = credentials()
        return if (original == null) latest == null else latest != null && latest.authentication == original.authentication
    }

    suspend fun execute(retry: Boolean): SessionActionResult {
        val rejected = SessionActionResult.Failure(R.string.page_error_authentication)
        if (invalidPin) return SessionActionResult.Failure(R.string.ssl_error_saved_certificate)
        if (!current() || (server != null && original == null)) return rejected
        try {
            if (server != null && authenticated) {
                val client = HttpClientFactory.createPinnedRest(server)
                try {
                    server.verify(client)
                    if (!current()) return rejected
                    val api = SoAISessionApi(client, requireNotNull(original?.header))
                    if (retry) {
                        val state = api.inspectSession(server.url, prefs.deviceId)
                        if (!current()) return rejected
                        when (state) {
                            SessionState.Unknown -> return SessionActionResult.Failure(R.string.session_action_failed)
                            SessionState.Revoked -> return if (label == null) SessionActionResult.Success else rejected
                            is SessionState.Active -> if (label != null && label == state.label) return persistLabel(label)
                        }
                    }
                    val result = if (label == null) api.logout(server.url)
                        else api.renameCurrentDevice(server.url, prefs.deviceId, label)
                    if (!current()) return rejected
                    if (result is SessionActionResult.Failure) return result
                    if (label == null) return SessionActionResult.Success
                } finally {
                    HttpClientRelease.release(client)
                }
            }
            return if (label != null && current()) persistLabel(label) else rejected
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: ServerIdentityException) {
            return SessionActionResult.Failure(R.string.server_identity_mismatch)
        } catch (exception: java.io.IOException) {
            return SessionActionResult.Failure(com.soai.android.web.WebPageFailure.networkMessageResource(exception))
        } catch (exception: Exception) {
            Log.e(TAG, "Session action failed", exception)
            return SessionActionResult.Failure(if (label == null) R.string.session_action_failed else R.string.device_name_update_failed)
        }
    }

    private suspend fun persistLabel(name: String): SessionActionResult {
        prefs.deviceLabel = name
        val installed = server == null || AndroidDeviceIdentityCookie.install(cookies, server.url, prefs.deviceIdentity())
        return if (installed) SessionActionResult.Success else SessionActionResult.Failure(R.string.device_identity_cookie_failed)
    }

    companion object {
        private const val TAG = "SettingsSession"
    }
}
