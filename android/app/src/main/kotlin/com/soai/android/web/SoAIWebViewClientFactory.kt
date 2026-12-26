// WebView navigation, page failures and certificate callbacks for web/SoAIWebViewClientFactory.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.soai.android.R
import com.soai.android.network.ServerOrigin
import com.soai.android.network.retryAfterMillis

interface SoAIWebPageOwner {
    val serverUri: Uri?
    val incognitoMode: Boolean
    fun onPageStarted(webView: WebView)
    fun onPageFinished(webView: WebView)
    fun onHistoryChanged(webView: WebView, url: String)
    fun onRenderProcessCrashed(webView: WebView)
    fun handleServerSslError(host: WebViewHost, handler: SslErrorHandler, error: SslError)
    fun openExternalUrl(uri: Uri)
    fun openNonHttpUrl(uri: Uri)
    fun onExternalNavigationFromBlankPage(webView: WebView)
}

object SoAIWebViewClientFactory {

    internal fun tapHighlightScript(pageUrl: String?, serverUrl: String?): String? {
        val serverOrigin = serverUrl?.let { ServerOrigin.normalize(it) } ?: return null
        if (pageUrl == null || ServerOrigin.normalize(pageUrl) != serverOrigin) return null
        return "document.documentElement?.style.setProperty('-webkit-tap-highlight-color', 'transparent')"
    }

    fun create(context: Context, host: WebViewHost, owner: SoAIWebPageOwner): WebViewClient {
        return object : WebViewClient() {
            private val pageLoad = host.pageLoad

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!host.acceptsNavigationFrom(view)) return
                val loading = pageLoad.onStarted(url, ::showFailure)
                if (!pageLoad.accepts(url)) return
                owner.onPageStarted(host.webView)
                if (loading) host.onPageStarted()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (host.acceptsNavigationFrom(view) && pageLoad.accepts(url)) host.onPageReady()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!host.acceptsNavigationFrom(view) || !pageLoad.accepts(url)) return
                host.hideLoadProgress()
                if (!owner.incognitoMode) {
                    CookieManager.getInstance().flush()
                }
                if (pageLoad.onFinished() != null) return
                host.onPageReady()
                if (!host.hasLivePage) return
                tapHighlightScript(host.webView.url, owner.serverUri?.toString())?.let { script ->
                    host.webView.evaluateJavascript(script, null)
                }
                owner.onPageFinished(host.webView)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url != null && host.acceptsNavigationFrom(view) && view.url == url && pageLoad.accepts(url)) {
                    owner.onHistoryChanged(view, url)
                }
            }

            private fun failPage(url: String, messageResource: Int, retryAfter: Long? = null) {
                if (!host.acceptsNavigation || !pageLoad.onFailure(messageResource, url, retryAfter)) return
                showFailure(messageResource, retryAfter)
            }

            private fun showFailure(messageResource: Int, retryAfter: Long? = null) {
                host.hideLoadProgress()
                host.showError(context.getString(messageResource), WebPageFailure.isRecoverable(messageResource), retryAfter,
                    retainContent = messageResource == R.string.page_error_certificate || messageResource == R.string.page_error_authentication)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return
                val networkAvailable = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
                failPage(request.url.toString(), WebPageFailure.messageResource(error?.errorCode, networkAvailable))
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val statusCode = errorResponse?.statusCode ?: return
                if (request?.isForMainFrame == true) {
                    val retryAfter = errorResponse.responseHeaders?.entries?.firstOrNull {
                        it.key.equals("Retry-After", ignoreCase = true)
                    }?.value
                    failPage(request.url.toString(), WebPageFailure.httpMessageResource(statusCode), retryAfterMillis(retryAfter))
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                if (!host.active || view !== host.webView) return true
                host.rendererLost()
                owner.onRenderProcessCrashed(host.webView)
                return true
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                val sslHandler = handler ?: return
                if (error == null || !host.acceptsNavigationFrom(view)) {
                    sslHandler.cancel()
                    return
                }
                owner.handleServerSslError(host, sslHandler, error)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                if (!host.acceptsNavigationFrom(view)) return true
                if (request?.isForMainFrame != true) return false

                val url = request.url ?: return false
                val server = owner.serverUri ?: return false

                val scheme = url.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    if (ServerOrigin.isSameOrigin(url, server)) {
                        if (request.isRedirect) pageLoad.request(url.toString())
                        return false
                    }
                    owner.openExternalUrl(url)
                    dismissBlankSourcePage(view)
                    return true
                }

                owner.openNonHttpUrl(url)
                dismissBlankSourcePage(view)
                return true
            }

            private fun dismissBlankSourcePage(view: WebView?) {
                if (view == null) return
                if (view.url != null) return
                owner.onExternalNavigationFromBlankPage(view)
            }
        }
    }
}
