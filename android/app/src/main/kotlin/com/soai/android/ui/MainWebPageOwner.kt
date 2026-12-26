// WebUI page loading, certificate trust and lifecycle for ui/MainWebPageOwner.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebView
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.network.LocalNetworkAccess
import com.soai.android.network.ServerConnection
import com.soai.android.network.ServerOrigin
import com.soai.android.notifications.SoAINotificationLaunchRouter
import com.soai.android.notifications.SoAINotificationPresenter
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.AndroidDeviceIdentityCookie
import com.soai.android.web.ExternalNavigation
import com.soai.android.web.PopupWebViewController
import com.soai.android.web.SoAISessionCookies
import com.soai.android.web.SoAIWebPageOwner
import com.soai.android.web.WebPageFailure
import com.soai.android.web.WebPageRoute
import com.soai.android.web.WebSessionDataOwner
import com.soai.android.web.WebViewDataCleaner
import com.soai.android.web.WebViewHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MainWebPageOwner(
    private val activity: MainActivity,
    private val prefs: AppPreferences,
    private val dialogs: LifecycleDialogRegistry,
    private val popupController: PopupWebViewController,
    private val trustController: ServerTrustController,
    private val localNetworkPermission: LocalNetworkPermission,
    private val launchRouter: SoAINotificationLaunchRouter,
    private val releaseCapabilities: (WebView) -> Unit,
    private val mainHost: () -> WebViewHost,
    private val recreateMainWebView: (Boolean) -> Unit,
    private val showMessage: (String) -> Unit
) : SoAIWebPageOwner, WebSessionDataOwner {
    private var rendererRecoveryAttempted = false
    private var pageLoadGeneration = 0L
    private var pageLoadJob: Job? = null
    private var pageConnection: ServerConnection? = null
    private var resumeRoute: String? = null

    init {
        WebViewDataCleaner.registerSessionOwner(this)
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    pageConnection?.takeIf { it == prefs.connection() }?.let { observeSession(it.url) }
                    delay(2000L)
                }
            }
        }
    }

    override fun onSessionDataClearing() {
        cancelPageLoad()
        popupController.dismissAll()
        trustController.resetSessionTrust()
        releaseCapabilities(mainHost().webView)
        pageConnection = null
        resumeRoute = null
        lastAuthentication = null
        ambiguousSession = false
        launchRouter.cancel()
        mainHost().discardSession()
    }

    fun saveState(outState: Bundle) {
        if (!prefs.incognitoMode) outState.putString(RESUME_ROUTE, currentRoute())
    }

    fun restoreState(savedState: Bundle?) {
        if (!prefs.incognitoMode) resumeRoute = savedState?.getString(RESUME_ROUTE)
    }

    fun rememberRoute() {
        resumeRoute = currentRoute()
    }

    private fun currentRoute(): String? {
        val host = mainHost()
        return if (host.canOpenRoute) WebPageRoute.resumable(host.pageUrl, prefs.serverUrl) ?: resumeRoute
        else resumeRoute
    }

    private fun ownsContent(): Boolean {
        val connection = pageConnection ?: return false
        if (!mainHost().active || connection != prefs.connection() || ambiguousSession ||
            WebViewDataCleaner.sessionCleanupInProgress) return false
        val credentials = SoAISessionCookies.current(connection.url)
        return credentials != null && credentials.authentication == lastAuthentication
    }

    fun loadWebUI() {
        prepareLoad { serverUrl, route, retained ->
            val host = mainHost()
            if (retained) host.restoreVerifiedContent()
            if (retained && host.hasLivePage && (route == null || host.canOpenRoute)) {
                host.hideLoadProgress()
                if (route != null) {
                    resumeRoute = route
                    host.openRoute(route)
                }
            } else {
                resumeRoute = route ?: currentRoute()
                host.load(WebPageRoute.url(serverUrl, resumeRoute))
            }
        }
    }

    fun openLaunchedPage() {
        if (!mainHost().hasLivePage || launchRouter.hasPending ||
            activity.intent.getBooleanExtra(SoAINotificationPresenter.REVIEW_CERTIFICATE, false)
        ) loadWebUI()
    }

    fun reload() {
        val host = mainHost()
        if (host.hasLivePage && !launchRouter.hasPending) prepareLoad { _, _, _ -> host.hardReload() }
        else loadWebUI()
    }

    fun destroy() {
        cancelPageLoad()
        WebViewDataCleaner.unregisterSessionOwner(this)
    }

    fun handleBack(leave: () -> Unit) {
        cancelPageLoad()
        val host = mainHost()
        host.settleVerification()
        if (!ownsContent()) return leave()
        if (!launchRouter.hasPending) return host.handleBack(serverUri, leave)
        launchRouter.cancel()
        if (prefs.incognitoMode || lastAuthentication == null) return leave()
        if (host.canDismissCover) host.restoreVerifiedContent()
        if (!host.hasLivePage) leave()
    }

    fun cancelPageLoad() {
        pageLoadGeneration += 1L
        if (pageLoadJob?.isActive == true) mainHost().settleVerification()
        pageLoadJob?.cancel()
        pageLoadJob = null
    }

    private fun prepareLoad(onReady: (String, String?, Boolean) -> Unit) {
        cancelPageLoad()
        val generation = pageLoadGeneration
        val host = mainHost()
        host.onLoadRequested()
        WebViewDataCleaner.runWhenSessionDataReady {
            if (!isCurrentPageLoad(generation, host)) return@runWhenSessionDataReady
            val serverUrl = prefs.serverUrl ?: return@runWhenSessionDataReady
            var submitted = false
            pageLoadJob = activity.lifecycleScope.launch {
                host.showLoadStarted()
                val blocked = withContext(Dispatchers.IO) { LocalNetworkAccess.serverBlocked(activity, serverUrl) }
                if (!isCurrentPageLoad(generation, host)) return@launch
                if (blocked && !localNetworkPermission.request()) {
                    if (isCurrentPageLoad(generation, host)) {
                        host.hideLoadProgress()
                        host.showError(activity.getString(R.string.local_network_access_required), retainContent = true)
                        localNetworkPermission.showDenied(host.webView.rootView)
                    }
                    return@launch
                }
                if (!isCurrentPageLoad(generation, host)) return@launch
                if (!trustController.preparePageLoad(host, launchRouter.hasPending)) {
                    if (isCurrentPageLoad(generation, host)) {
                        host.hideLoadProgress()
                        if (!LocalNetworkAccess.permissionGranted(activity)) {
                            localNetworkPermission.offerSettings(host.webView.rootView)
                        }
                    }
                    return@launch
                }
                if (!isCurrentPageLoad(generation, host)) return@launch
                val verified = prefs.connection() ?: return@launch
                val installed = AndroidDeviceIdentityCookie.install(CookieManager.getInstance(), serverUrl, prefs.deviceIdentity())
                if (!isCurrentPageLoad(generation, host) || verified != prefs.connection()) return@launch
                if (!installed) {
                    host.hideLoadProgress()
                    host.showError(activity.getString(R.string.device_identity_cookie_failed), retainContent = true)
                    return@launch
                }
                val route = launchRouter.consumeRoute(verified) { failure ->
                    if (launchRouter.hasPending) {
                        host.showError(activity.getString(failure.message),
                            WebPageFailure.isRecoverable(failure.message), failure.retryAfterMillis, retainContent = true)
                    } else showMessage(activity.getString(failure.message))
                }
                if (!isCurrentPageLoad(generation, host) || launchRouter.hasPending || verified != prefs.connection()) return@launch
                val retained = ownsContent()
                pageConnection = verified
                submitted = true
                onReady(serverUrl, route, retained)
            }.also { job ->
                job.invokeOnCompletion {
                    if (!submitted && isCurrentPageLoad(generation, host)) host.settleVerification()
                }
            }
        }
    }

    private fun isCurrentPageLoad(generation: Long, host: WebViewHost): Boolean {
        return generation == pageLoadGeneration && host === mainHost() && host.active && !activity.isFinishing && !activity.isDestroyed
    }

    override val serverUri: Uri?
        get() = prefs.serverUrl?.let(Uri::parse)

    override val incognitoMode: Boolean
        get() = prefs.incognitoMode

    override fun onPageStarted(webView: WebView) {
        val main = webView === mainHost().webView
        if (main && !launchRouter.hasPending) cancelPageLoad()
        trustController.cancelFor(webView, keepPageApproval = main && launchRouter.hasPending)
        releaseCapabilities(webView)
    }

    private var lastAuthentication: String? = null
    private var ambiguousSession = false

    override fun onHistoryChanged(webView: WebView, url: String) {
        val server = prefs.serverUrl ?: return
        if (webView !== mainHost().webView || ServerOrigin.normalize(url.substringBefore('#')) != ServerOrigin.normalize(server)) return
        if (mainHost().canOpenRoute) resumeRoute = WebPageRoute.resumable(url, server)
        observeSession(server)
    }

    private fun observeSession(server: String) {
        if (WebViewDataCleaner.sessionCleanupInProgress) return
        val credentials = SoAISessionCookies.current(server)
        if (credentials == null) {
            if (ambiguousSession) return
            if (mainHost().retainingContent) pageConnection = null
            launchRouter.cancel()
            ambiguousSession = true
            SoAINotificationServiceController.sync(activity)
            return
        }
        val authentication = credentials.authentication
        if (lastAuthentication == authentication && !ambiguousSession) return
        if (lastAuthentication != null && lastAuthentication != authentication) {
            launchRouter.cancel()
        }
        if (mainHost().retainingContent) pageConnection = null
        ambiguousSession = false
        lastAuthentication = authentication
        SoAINotificationServiceController.sync(activity)
    }

    override fun onPageFinished(webView: WebView) {
        if (!prefs.incognitoMode) prefs.webCachePopulated = true
        val host = mainHost()
        if (webView != host.webView) return
        prefs.serverUrl?.let(::observeSession)
        rendererRecoveryAttempted = false
        if (launchRouter.hasPending && pageLoadJob?.isActive != true) loadWebUI()
        resumeRoute = WebPageRoute.resumable(host.pageUrl, prefs.serverUrl)
        SoAINotificationServiceController.sync(activity)
    }

    override fun onRenderProcessCrashed(webView: WebView) {
        if (popupController.handleRenderProcessCrash(webView)) {
            showMessage(activity.getString(R.string.webview_crashed))
            return
        }
        if (webView != mainHost().webView || mainHost().sessionDiscarded) return
        if (rendererRecoveryAttempted) {
            recreateMainWebView(false)
            mainHost().showError(activity.getString(R.string.webview_crashed))
            return
        }
        rendererRecoveryAttempted = true
        recreateMainWebView(true)
    }

    override fun handleServerSslError(
        host: WebViewHost,
        handler: SslErrorHandler,
        error: SslError
    ) {
        trustController.handleSslError(host, handler, error)
    }

    override fun openExternalUrl(uri: Uri) {
        ExternalNavigation.openInExternalApp(activity, uri) {
            showMessage(activity.getString(R.string.error_opening_link))
        }
    }

    override fun openNonHttpUrl(uri: Uri) {
        ExternalNavigation.confirmAndOpenNonHttp(activity, dialogs, uri) {
            showMessage(activity.getString(R.string.error_opening_link))
        }
    }

    override fun onExternalNavigationFromBlankPage(webView: WebView) {
        popupController.close(webView)
    }

    override fun onCertificateClearing() {
        cancelPageLoad()
        trustController.resetSessionTrust()
        popupController.clearSslPreferences()
        popupController.dismissAll()
        mainHost().discardSession()
    }

    fun onTrustedCertificateReset() {
        if (!mainHost().sessionDiscarded) return
        recreateMainWebView(true)
    }

    private companion object {
        const val RESUME_ROUTE = "main_page_route"
    }
}
