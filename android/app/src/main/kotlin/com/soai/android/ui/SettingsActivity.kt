// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.transition.TransitionManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.snackbar.Snackbar
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivitySettingsBinding
import com.soai.android.network.CertificateUtils
import com.soai.android.network.SavedCertificate
import com.soai.android.notifications.SoAINotificationPresenter
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.WebViewDataCleaner
import com.soai.android.web.SoAISessionCookies

class SettingsActivity : AppCompatActivity() {

    private val localNetworkPermission = LocalNetworkPermission(this)
    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: AppPreferences
    private lateinit var wakeOnLanSettings: WakeOnLanSettings
    private lateinit var sessionController: SettingsSessionController
    private val dialogs = LifecycleDialogRegistry(this)
    private var certificateReset = false
    private var leavingSession = false

    private lateinit var notificationSettings: NotificationSettingsController

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationSettings.onPermissionResult(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        localNetworkPermission.restoreState(savedInstanceState)
        if (savedInstanceState?.getBoolean(CERTIFICATE_RESET) == true) reportCertificateReset()

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ContentWindowInsets.applyBottom(binding.contentContainer)

        prefs = AppPreferences.getInstance(this)

        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { if (!sessionController.busy) finish() }

        notificationSettings = NotificationSettingsController(
            this, binding, prefs, dialogs, ::showMessage,
            {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )
        setupSwitches()
        setupButtons()
        wakeOnLanSettings = WakeOnLanSettings(this, binding, prefs, localNetworkPermission, ::showMessage)
        wakeOnLanSettings.initialize()
        sessionController = SettingsSessionController(this, binding, prefs, dialogs, localNetworkPermission, ::showMessage)
        sessionController.initialize()
        updateTrustedCertificateUI()
        if (savedInstanceState?.getBoolean(LEAVING_SESSION) == true) returnAfterCleanup()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        localNetworkPermission.saveState(outState)
        outState.putBoolean(CERTIFICATE_RESET, certificateReset)
        outState.putBoolean(LEAVING_SESSION, leavingSession)
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        super.onPause()
        if (::binding.isInitialized) {
            wakeOnLanSettings.persist()
        }
    }

    override fun onResume() {
        super.onResume()
        WebViewDataCleaner.runWhenSessionDataReady {
            if (isDestroyed || isFinishing) return@runWhenSessionDataReady
            refreshSessionSettings()
        }
    }

    private fun refreshSessionSettings() {
        binding.incognitoSwitch.isChecked = prefs.incognitoMode
        binding.incognitoSwitch.isEnabled = !sessionController.busy
        updateActionVisibility()
        updateTrustedCertificateUI()
        notificationSettings.bind()
    }

    private fun setupSwitches() {
        binding.incognitoSwitch.isSaveEnabled = false
        binding.androidNotificationsSwitch.isSaveEnabled = false
        binding.incognitoSwitch.isChecked = prefs.incognitoMode
        binding.incognitoSwitch.isEnabled = !WebViewDataCleaner.sessionCleanupInProgress
        binding.incognitoSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked == prefs.incognitoMode) return@setOnCheckedChangeListener
            if (sessionController.busy) {
                binding.incognitoSwitch.isChecked = prefs.incognitoMode
                return@setOnCheckedChangeListener
            }
            binding.incognitoSwitch.isEnabled = false
            binding.androidNotificationsSwitch.isEnabled = false
            if (isChecked) prefs.incognitoMode = true
            SoAINotificationServiceController.stop(this)
            SoAINotificationPresenter.cancelDisplayed(this)
            WebViewDataCleaner.clearSessionData {
                if (!isChecked) prefs.incognitoMode = false
                if (!isDestroyed && !isFinishing) refreshSessionSettings()
                else SoAINotificationServiceController.sync(applicationContext)
            }
        }

        notificationSettings.bind()
    }

    private fun setupButtons() {
        binding.resetTrustedCertButton.setOnClickListener {
            dialogs.confirm(R.string.reset_trusted_certificate, R.string.reset_trusted_certificate_confirm, R.string.reset) {
                if (sessionController.busy) return@confirm
                prefs.clearTrustedServerCertificate()
                WebViewDataCleaner.clearCertificateDecisions()
                SoAINotificationServiceController.restart(this)
                reportCertificateReset()
                updateTrustedCertificateUI()
                updateActionVisibility()
                showMessage(getString(R.string.trusted_certificate_cleared))
            }
        }

        binding.clearCacheButton.setOnClickListener {
            dialogs.confirm(R.string.clear_cache, R.string.clear_cache_confirm, R.string.clear) {
                WebViewDataCleaner.clearCache()
                updateActionVisibility()
                showMessage(getString(R.string.cache_cleared))
            }
        }

        binding.changeServerButton.setOnClickListener {
            dialogs.confirm(R.string.change_server, R.string.change_server_confirm, R.string.change, ::performChangeServer)
        }
    }

    private fun reportCertificateReset() {
        certificateReset = true
        setResult(RESULT_TRUSTED_CERTIFICATE_RESET)
    }

    private fun performChangeServer() {
        if (sessionController.busy) return
        SoAINotificationPresenter.cancelDisplayed(this)
        SoAINotificationServiceController.stop(this)
        WebViewDataCleaner.clearSessionData { prefs.clearServerState() }
        returnAfterCleanup()
    }

    internal fun returnAfterCleanup() {
        if (leavingSession) return
        leavingSession = true
        WebViewDataCleaner.runWhenSessionDataReady {
            if (isDestroyed || isFinishing) return@runWhenSessionDataReady
            if (prefs.hasConnectedServer()) AppNavigation.openMainAndClearTask(this)
            else AppNavigation.openConnectionAndClearTask(this)
        }
    }

    private fun updateActionVisibility() {
        val serverUrl = prefs.connection()?.url
        val hasServer = prefs.hasConnectedServer()
        val authenticated = serverUrl != null && SoAISessionCookies.current(serverUrl)?.authentication != null
        val hasTrustedCertificate = prefs.savedCertificate() != SavedCertificate.Absent
        val availability = SettingsActionAvailability.resolve(
            hasServer = hasServer,
            hasAuthentication = hasServer && authenticated,
            hasCache = prefs.webCachePopulated,
            hasTrustedCertificate = hasTrustedCertificate
        )
        if (binding.root.isLaidOut) TransitionManager.beginDelayedTransition(binding.contentContainer)
        binding.logoutButton.isVisible = availability.logout
        binding.clearCacheButton.isVisible = availability.clearCache
        binding.changeServerButton.isVisible = availability.changeServer
        binding.settingsDataDivider.isVisible = availability.dataSection
        binding.settingsDataTitle.isVisible = availability.dataSection
        binding.settingsSecurityTitle.isVisible = hasServer
        binding.trustedCertStatusText.isVisible = hasServer
        binding.resetTrustedCertButton.isVisible = availability.resetCertificate
        binding.androidNotificationsSwitch.isVisible = hasServer
        binding.androidNotificationsDescription.isVisible = hasServer
    }

    private fun updateTrustedCertificateUI() {
        binding.trustedCertStatusText.text = when (val certificate = prefs.savedCertificate()) {
            SavedCertificate.Invalid -> getString(R.string.ssl_error_saved_certificate)
            SavedCertificate.Absent -> getString(R.string.no_trusted_certificate)
            is SavedCertificate.Binding -> getString(
                R.string.trusted_certificate_installed,
                certificate.origin,
                CertificateUtils.formatHexFingerprint(certificate.fingerprint)
            )
        }
    }

    private fun showMessage(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
    }

    companion object {
        const val RESULT_TRUSTED_CERTIFICATE_RESET = RESULT_FIRST_USER
        private const val LEAVING_SESSION = "leaving_session"
        private const val CERTIFICATE_RESET = "trusted_certificate_reset"
    }
}

internal data class SettingsActionAvailability(
    val logout: Boolean,
    val clearCache: Boolean,
    val changeServer: Boolean,
    val dataSection: Boolean,
    val resetCertificate: Boolean
) {
    companion object {
        fun resolve(
            hasServer: Boolean,
            hasAuthentication: Boolean,
            hasCache: Boolean,
            hasTrustedCertificate: Boolean
        ): SettingsActionAvailability {
            return SettingsActionAvailability(
                logout = hasAuthentication,
                clearCache = hasCache,
                changeServer = hasServer,
                dataSection = hasAuthentication || hasCache || hasServer,
                resetCertificate = hasTrustedCertificate
            )
        }
    }
}
