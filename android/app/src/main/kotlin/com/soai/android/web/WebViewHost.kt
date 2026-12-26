// WebView configuration, page stages and Back handling for web/WebViewHost.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import com.google.android.material.R
import com.google.android.material.color.MaterialColors
import com.soai.android.databinding.PageStatusBinding
import com.soai.android.network.ServerOrigin
import org.json.JSONObject

class WebViewHost(
    activity: Activity,
    status: PageStatusBinding,
    startsCovered: Boolean
) {
    private data class PageFailureNotice(val message: String, val recoverable: Boolean)

    val webView = WebView(activity)
    private val stages = WebPageStageTracker(if (startsCovered) WebPageStage.LOADING else WebPageStage.CONTENT)
    private var pageStatus = WebPageStatus(status)
    private var failureNotice: PageFailureNotice? = null
    private var retry: () -> Unit = {}
    private var restoringHistory = false
    internal val pageLoad = WebPageLoadState()
    internal var sessionDiscarded = false
        private set
    internal var rendererGone = false
        private set
    internal var onLoadRequested: () -> Unit = {}
    internal val themeCrossfade = ThemeCrossfade()
    internal val backNavigation = WebBackNavigation()

    internal var onFailure: ((recoverable: Boolean, retryAfterMillis: Long?) -> Unit)? = null
    internal var onContent: () -> Unit = {}
    internal var onDestroyed: () -> Unit = {}

    init {
        WebViewDataCleaner.register(webView)
        attachTo(status.webViewContainer)
        renderStage(false)
    }

    internal val active: Boolean
        get() = !sessionDiscarded && !rendererGone

    internal val acceptsNavigation: Boolean
        get() = active && !stages.verificationRequired

    internal fun acceptsNavigationFrom(view: WebView?): Boolean = acceptsNavigation && view === webView

    internal val hasLivePage: Boolean
        get() = stages.stage == WebPageStage.CONTENT

    internal val canOpenRoute: Boolean
        get() = active && hasLivePage && !stages.navigationPending && pageLoad.accepts(webView.url)

    internal val retainingContent: Boolean get() = stages.stage == WebPageStage.COVERED

    internal val canDismissCover: Boolean
        get() = stages.canDismissCover

    internal val pageUrl: String?
        get() = if (rendererGone || stages.stage == WebPageStage.LOADING) null else webView.url

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(incognitoMode: Boolean, onRetry: () -> Unit) {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)

        webView.settings.apply {
            javaScriptEnabled = true
            safeBrowsingEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = if (incognitoMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = true
        }

        retry = onRetry
        pageStatus.setRetryAction(onRetry)
    }

    fun moveTo(status: PageStatusBinding) {
        pageStatus.release()
        (webView.parent as? ViewGroup)?.removeView(webView)
        attachTo(status.webViewContainer)
        pageStatus = WebPageStatus(status)
        pageStatus.setRetryAction(retry)
        renderStage(false)
        if (stages.navigationPending) showLoadStarted()
    }

    fun handleBack(server: Uri?, leave: () -> Unit) {
        if (!acceptsNavigation) return leave()
        fun navigate() {
            if (!acceptsNavigation) return
            if (!webView.canGoBack()) return leave()
            onLoadRequested()
            restoringHistory = !hasLivePage
            if (restoringHistory) pageLoad.request()
            webView.goBack()
        }

        val url = webView.url
        if (!hasLivePage || !webView.isShown || url == null || server == null ||
            !ServerOrigin.isSameOrigin(url.toUri(), server)
        ) {
            navigate()
            return
        }

        val request = backNavigation.begin() ?: return
        webView.evaluateJavascript(request.script) { result ->
            if (backNavigation.complete(request, result) && webView.hasWindowFocus() &&
                webView.isShown && webView.url == url
            ) {
                navigate()
            }
        }
    }

    internal fun load(url: String) {
        stages.onVerified()
        pageLoad.request(url)
        webView.loadUrl(url)
    }

    internal fun retryPopup() {
        if (!active) return
        stages.onVerified()
        pageLoad.request(webView.url)
        webView.reload()
    }

    internal fun rendererLost() {
        rendererGone = true
        onLoadRequested()
        backNavigation.cancel()
    }

    internal fun onPageStarted() {
        if (!acceptsNavigation) return
        onLoadRequested()
        stages.onNavigationStarted()
        showLoadStarted()
    }

    internal fun onPageReady() {
        if (restoringHistory) stages.onNavigationStarted()
        if (stages.onContentReady()) revealContent()
    }

    internal fun restoreVerifiedContent() {
        if (stages.restoreVerifiedContent()) revealContent()
    }

    private fun revealContent() {
        pageStatus.hideProgress()
        restoringHistory = false
        failureNotice = null
        renderStage(true)
        onContent()
    }

    fun showLoadStarted() {
        backNavigation.cancel()
        when (stages.stage) {
            WebPageStage.CONTENT -> pageStatus.showProgress(0)
            WebPageStage.LOADING -> pageStatus.showLoading(true)
            WebPageStage.COVERED, WebPageStage.FAILED -> pageStatus.showRetrying(true)
        }
    }

    fun setLoadProgress(progress: Int) {
        if (!hasLivePage || !stages.navigationPending) return
        if (progress == PROGRESS_COMPLETE) pageStatus.hideProgress() else pageStatus.showProgress(progress)
    }

    internal fun settleVerification() {
        if (!active) return
        hideLoadProgress()
        if (pageStatus.retrying) renderStage(false)
    }

    fun hideLoadProgress() {
        pageStatus.hideProgress()
    }

    fun showError(
        message: String,
        recoverable: Boolean = false,
        retryAfterMillis: Long? = null,
        retainContent: Boolean = false
    ) {
        restoringHistory = false
        backNavigation.cancel()
        stages.onFailed(retainContent, recoverable)
        failureNotice = PageFailureNotice(message, recoverable && onFailure != null)
        renderStage(true)
        onFailure?.invoke(recoverable, retryAfterMillis)
    }

    fun discardSession() {
        if (sessionDiscarded) return
        sessionDiscarded = true
        themeCrossfade.cancel()
        webView.stopLoading()
        webView.settings.javaScriptEnabled = false
        webView.loadUrl("about:blank")
        onLoadRequested()
        backNavigation.cancel()
        stages.onSessionDiscarded()
        renderStage(false)
    }

    fun openRoute(route: String) {
        webView.evaluateJavascript("window.location.hash=${JSONObject.quote("#$route")};", null)
    }

    fun hardReload() {
        pageLoad.request(webView.url)
        webView.clearCache(true)
        webView.reload()
    }

    fun destroy() {
        sessionDiscarded = true
        themeCrossfade.cancel()
        backNavigation.cancel()
        pageStatus.release()
        onDestroyed()
        WebViewDataCleaner.unregister(webView)
        if (!rendererGone) {
            webView.stopLoading()
            webView.webChromeClient = WebChromeClient()
            webView.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean = true
            }
            webView.clearHistory()
        }
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    private fun attachTo(container: ViewGroup) {
        webView.setBackgroundColor(MaterialColors.getColor(container, R.attr.colorSurface))
        container.addView(webView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun renderStage(animated: Boolean) {
        val notice = failureNotice
        webView.importantForAccessibility = if (hasLivePage) {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        when (stages.stage) {
            WebPageStage.CONTENT -> pageStatus.showContent(animated)
            WebPageStage.LOADING -> {
                pageStatus.hideProgress()
                pageStatus.showLoading(animated)
            }
            WebPageStage.COVERED, WebPageStage.FAILED -> {
                pageStatus.hideProgress()
                if (notice != null) pageStatus.showFailure(notice.message, notice.recoverable, animated)
                webView.clearFocus()
            }
        }
    }

    companion object {
        private const val PROGRESS_COMPLETE = 100
    }
}
