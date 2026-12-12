// WebUI host lifecycle and Android integration for ui/MainActivity.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.webkit.CookieManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.android.material.snackbar.Snackbar
import com.soai.android.R
import com.soai.android.SoAIApplication
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivityMainBinding
import com.soai.android.notifications.SoAINotificationLaunchRouter
import com.soai.android.web.PopupWebViewController
import com.soai.android.web.SoAIWebChromeClientFactory
import com.soai.android.web.SoAIWebViewClientFactory
import com.soai.android.web.WebFileChooser
import com.soai.android.web.WebPermissionMediator
import com.soai.android.web.WebViewDataCleaner
import com.soai.android.web.WebViewHost

class MainActivity : AppCompatActivity() {

    private val localNetworkPermission = LocalNetworkPermission(this)
    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences
    private lateinit var mainHost: WebViewHost
    private lateinit var trustController: ServerTrustController
    private lateinit var pageOwner: MainWebPageOwner
    private var configuredIncognitoMode = false
    private val dialogs = LifecycleDialogRegistry(this)

    private val fileChooserLauncher: ActivityResultLauncher<Intent> = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> fileChooser.handleResult(result) }

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == SettingsActivity.RESULT_TRUSTED_CERTIFICATE_RESET) {
            pageOwner.onTrustedCertificateReset()
        }
    }

    private val runtimePermissionLauncher: ActivityResultLauncher<Array<String>> =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { grants -> permissionMediator.onRuntimePermissionsResult(grants) }

    private val cameraPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted -> fileChooser.onCameraPermissionResult(granted) }

    private val fileChooser = WebFileChooser(
        activity = this,
        launchIntent = { intent -> fileChooserLauncher.launch(intent) },
        requestCameraPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
        onPickerUnavailable = { showSnackbar(getString(R.string.error_opening_file_picker)) }
    )

    private val permissionMediator = WebPermissionMediator(
        launchRuntimePermissions = { permissions -> runtimePermissionLauncher.launch(permissions) },
        serverUri = { serverUri },
        runtimePermissionGranted = { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }
    )

    private val launchRouter = SoAINotificationLaunchRouter(
        activity = this,
        openExternalUrl = { uri -> pageOwner.openExternalUrl(uri) }
    )

    private val popupController = PopupWebViewController(
        activity = this,
        serverUri = { serverUri },
        configureHost = { host, onTitleChanged ->
            configureWebViewHost(host, isMain = false, onTitleChanged = onTitleChanged)
        },
        onPopupDismissed = { webView ->
            fileChooser.cancelFor(webView)
            permissionMediator.cancelFor(webView)
            trustController.cancelFor(webView)
        }
    )

    private val serverUri: Uri?
        get() = prefs.serverUrl?.toUri()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fileChooser.restoreState(savedInstanceState)
        permissionMediator.restoreAndroidRequestInFlight(
            savedInstanceState?.getBoolean("capture_permission_in_flight") == true
        )
        localNetworkPermission.restoreState(savedInstanceState)
        SoAIWindowSystemBars.hideStatusBar(window)
        prefs = AppPreferences.getInstance(this)
        if (!prefs.hasConnectedServer()) {
            prefs.clearServerState()
            AppNavigation.openConnectionAndClearTask(this)
            return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ContentWindowInsets.applyBottom(binding.contentContainer)

        trustController = ServerTrustController(this, prefs)
        pageOwner = MainWebPageOwner(
            activity = this,
            prefs = prefs,
            dialogs = dialogs,
            popupController = popupController,
            trustController = trustController,
            localNetworkPermission = localNetworkPermission,
            mainHost = { mainHost },
            recreateMainWebView = { loadImmediately -> recreateMainWebView(loadImmediately) },
            showMessage = ::showSnackbar
        )
        configuredIncognitoMode = prefs.incognitoMode

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        binding.toolbar.overflowIcon = ContextCompat.getDrawable(this, R.drawable.ic_overflow_horiz)
        createMainWebView()
        setupBackPressHandler()
        loadWebUI()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::mainHost.isInitialized) return
        pageOwner.prepareLoad { serverUrl ->
            launchRouter.dispatch(mainHost.webView, intent, serverUrl)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::mainHost.isInitialized) return
        if (configuredIncognitoMode != prefs.incognitoMode) {
            configuredIncognitoMode = prefs.incognitoMode
            WebViewDataCleaner.clearSessionData {
                if (!isFinishing && !isDestroyed) recreateMainWebView()
            }
            return
        }
        if (!prefs.incognitoMode) return
        if (!SoAIApplication.instance.consumeIncognitoInvalidation()) return

        WebViewDataCleaner.clearSessionData {
            if (!isFinishing && !isDestroyed) recreateMainWebView()
        }
    }

    override fun onPause() {
        if (::trustController.isInitialized) trustController.onHostPaused()
        if (::mainHost.isInitialized) {
            if (!permissionMediator.hasPendingRequest()) {
                mainHost.webView.onPause()
            }
            mainHost.backNavigation.cancel()
            popupController.pauseAll()
        }
        super.onPause()
        if (!prefs.incognitoMode) {
            CookieManager.getInstance().flush()
        }
    }

    override fun onResume() {
        super.onResume()
        SoAIWindowSystemBars.hideStatusBar(window)
        if (::mainHost.isInitialized) {
            mainHost.webView.onResume()
            popupController.resumeAll()
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (::trustController.isInitialized) trustController.onHostResumed()
    }

    override fun onStop() {
        super.onStop()
        if (!::mainHost.isInitialized) return
        if (!permissionMediator.hasPendingRequest()) {
            mainHost.webView.onPause()
        }
        if (!prefs.incognitoMode) return
        if (!isFinishing) return
        WebViewDataCleaner.clearSessionData()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        fileChooser.saveState(outState)
        outState.putBoolean("capture_permission_in_flight", permissionMediator.hasAndroidRequestInFlight())
        localNetworkPermission.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::pageOwner.isInitialized) pageOwner.destroy()
        fileChooser.cancelAll()
        permissionMediator.cancelPending()
        popupController.dismissAll()
        if (::trustController.isInitialized) {
            trustController.destroy()
        }
        if (::mainHost.isInitialized) {
            mainHost.destroy()
        }
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.menu_reload -> {
                pageOwner.prepareLoad { serverUrl ->
                    if (mainHost.webView.url.isNullOrBlank()) mainHost.webView.loadUrl(serverUrl)
                    else mainHost.hardReload()
                }
                true
            }
            R.id.menu_settings -> {
                settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
                true
            }
            R.id.menu_about -> {
                startActivity(Intent(this, AboutActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                mainHost.handleBack(serverUri) {
                    isEnabled = false
                    try {
                        onBackPressedDispatcher.onBackPressed()
                    } finally {
                        isEnabled = true
                    }
                }
            }
        })
    }

    private fun createMainWebView() {
        mainHost = MainWebViewHostFactory.create(this, binding) { host ->
            configureWebViewHost(host, isMain = true)
        }
    }

    private fun configureWebViewHost(
        host: WebViewHost,
        isMain: Boolean,
        onTitleChanged: (String) -> Unit = {}
    ) {
        host.configure(prefs.incognitoMode) {
            if (isMain) loadWebUI() else host.webView.reload()
        }
        host.webView.webViewClient = SoAIWebViewClientFactory.create(this, host, pageOwner)
        host.webView.webChromeClient = SoAIWebChromeClientFactory.create(
            host,
            popupController,
            fileChooser,
            permissionMediator,
            onTitleChanged
        )
    }

    private fun loadWebUI() {
        pageOwner.prepareLoad { serverUrl ->
            mainHost.webView.loadUrl(launchRouter.consume(intent, serverUrl))
        }
    }

    private fun recreateMainWebView(loadImmediately: Boolean = true) {
        pageOwner.cancelPageLoad()
        fileChooser.cancelAll()
        permissionMediator.cancelPending()
        trustController.cancelFor(mainHost.webView)
        mainHost.destroy()
        createMainWebView()
        if (loadImmediately) loadWebUI()
    }

    private fun showSnackbar(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }
}
