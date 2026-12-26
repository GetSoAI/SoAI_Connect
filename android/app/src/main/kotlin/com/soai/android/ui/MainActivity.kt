// WebUI host lifecycle and Android integration for ui/MainActivity.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.webkit.CookieManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.android.material.snackbar.Snackbar
import com.soai.android.R
import com.soai.android.SoAIApplication
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivityMainBinding
import com.soai.android.databinding.PageStatusBinding
import com.soai.android.network.ServerReachability
import com.soai.android.notifications.SoAINotificationLaunchRouter
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.PopupWebViewController
import com.soai.android.web.SoAIWebViewClientFactory
import com.soai.android.web.WebHostWindow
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
    private var appliedNightMode = Configuration.UI_MODE_NIGHT_UNDEFINED
    private val reachability by lazy { ServerReachability(applicationContext, prefs) }
    private val dialogs = LifecycleDialogRegistry(this)

    private val capabilities = MainPageCapabilities(this, { prefs }, ::showSnackbar)

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == SettingsActivity.RESULT_TRUSTED_CERTIFICATE_RESET) {
            pageOwner.onTrustedCertificateReset()
        }
    }

    private val launchRouter = SoAINotificationLaunchRouter(
        activity = this,
        openExternalUrl = { uri -> pageOwner.openExternalUrl(uri) }
    )

    private val popupController = PopupWebViewController(
        activity = this,
        serverUri = { serverUri },
        configureHost = { host, hostWindow, onTitleChanged ->
            configureWebViewHost(host, hostWindow, isMain = false, onTitleChanged = onTitleChanged)
        },
        onPopupDismissed = { webView ->
            capabilities.release(webView)
            trustController.cancelFor(webView)
        }
    )

    private val serverUri: Uri?
        get() = prefs.serverUrl?.toUri()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        capabilities.restoreState(savedInstanceState)
        localNetworkPermission.restoreState(savedInstanceState)
        SoAIWindowSystemBars.hideStatusBar(window)
        prefs = AppPreferences.getInstance(this)
        if (!prefs.hasConnectedServer()) {
            AppNavigation.openConnectionAndClearTask(this)
            return
        }
        launchRouter.restoreState(savedInstanceState, intent)
        createChrome()

        trustController = ServerTrustController(this, prefs, ::showSnackbar)
        pageOwner = MainWebPageOwner(
            activity = this,
            prefs = prefs,
            dialogs = dialogs,
            popupController = popupController,
            trustController = trustController,
            localNetworkPermission = localNetworkPermission,
            launchRouter = launchRouter,
            releaseCapabilities = capabilities::release,
            mainHost = { mainHost },
            recreateMainWebView = { loadImmediately -> recreateMainWebView(loadImmediately) },
            showMessage = ::showSnackbar
        )
        pageOwner.restoreState(savedInstanceState)
        configuredIncognitoMode = prefs.incognitoMode
        appliedNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

        createMainWebView()
        setupBackPressHandler()
        capabilities.discardUnfinishedDownload()
        pageOwner.loadWebUI()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (SoAINotificationLaunchRouter.isAlreadyConsumed(null, intent.flags)) return
        launchRouter.readLaunch(intent.extras)
        if (::mainHost.isInitialized) pageOwner.openLaunchedPage()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (!::mainHost.isInitialized || nightMode == appliedNightMode) return
        appliedNightMode = nightMode
        mainHost.themeCrossfade.run(window, { mainHost.webView }) {
            theme.applyStyle(R.style.Theme_SoAI, true)
            createChrome()
            mainHost.moveTo(PageStatusBinding.bind(binding.contentContainer))
        }
        popupController.applyTheme()
    }

    override fun onStart() {
        super.onStart()
        if (!::mainHost.isInitialized) return
        val modeChanged = configuredIncognitoMode != prefs.incognitoMode
        configuredIncognitoMode = prefs.incognitoMode
        if (!modeChanged && !mainHost.sessionDiscarded) return
        val discarded = mainHost
        WebViewDataCleaner.runWhenSessionDataReady {
            if (isFinishing || isDestroyed || discarded !== mainHost) return@runWhenSessionDataReady
            if (!prefs.hasConnectedServer()) AppNavigation.openConnectionAndClearTask(this)
            else recreateMainWebView()
        }
    }

    override fun onPause() {
        if (::trustController.isInitialized) trustController.onHostPaused()
        if (::mainHost.isInitialized) {
            if (!capabilities.captureRequestPending) {
                mainHost.webView.onPause()
            }
            mainHost.backNavigation.cancel()
            popupController.pauseAll()
        }
        super.onPause()
        if (!prefs.incognitoMode) {
            CookieManager.getInstance().flush()
            if (prefs.androidNotificationsEnabled && !isFinishing) SoAINotificationServiceController.sync(this)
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
        if (!capabilities.captureRequestPending) {
            mainHost.webView.onPause()
        }
        if (!prefs.incognitoMode) return
        if (!isFinishing) return
        WebViewDataCleaner.clearSessionData()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        capabilities.saveState(outState)
        localNetworkPermission.saveState(outState)
        launchRouter.saveState(outState)
        if (::mainHost.isInitialized) pageOwner.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::pageOwner.isInitialized) pageOwner.destroy()
        popupController.dismissAll()
        if (::trustController.isInitialized) {
            trustController.destroy()
        }
        if (::mainHost.isInitialized) {
            capabilities.release(mainHost.webView)
            mainHost.destroy()
        }
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        menuInflater.inflate(R.menu.menu_common, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.menu_reload) {
            pageOwner.reload()
            return true
        }
        return AppNavigation.handleMenu(this, item, settingsLauncher::launch) || super.onOptionsItemSelected(item)
    }

    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                pageOwner.handleBack {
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

    private fun createChrome() {
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ContentWindowInsets.applyBottom(binding.contentContainer)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        binding.toolbar.overflowIcon = ContextCompat.getDrawable(this, R.drawable.ic_overflow_horiz)
    }

    private fun createMainWebView() {
        mainHost = WebViewHost(this, PageStatusBinding.bind(binding.contentContainer), startsCovered = true)
        configureWebViewHost(mainHost, WebHostWindow(window, onBackPressedDispatcher), isMain = true)
        PageRecovery(this, reachability, mainHost, pageOwner::loadWebUI)
    }

    private fun configureWebViewHost(
        host: WebViewHost,
        hostWindow: WebHostWindow,
        isMain: Boolean,
        onTitleChanged: (String) -> Unit = {}
    ) {
        host.configure(prefs.incognitoMode) {
            if (isMain) pageOwner.loadWebUI() else host.retryPopup()
        }
        host.webView.webViewClient = SoAIWebViewClientFactory.create(this, host, pageOwner)
        capabilities.attach(host, hostWindow, popupController, onTitleChanged)
    }

    private fun recreateMainWebView(loadImmediately: Boolean = true) {
        pageOwner.cancelPageLoad()
        pageOwner.rememberRoute()
        capabilities.release(mainHost.webView)
        trustController.cancelFor(mainHost.webView)
        mainHost.destroy()
        createMainWebView()
        if (loadImmediately) pageOwner.loadWebUI()
    }

    private fun showSnackbar(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }
}
