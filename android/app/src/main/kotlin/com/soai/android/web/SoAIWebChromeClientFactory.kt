// WebView dialogs, uploads, permissions and fullscreen callbacks for web/SoAIWebChromeClientFactory.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

object SoAIWebChromeClientFactory {

    fun create(
        host: WebViewHost,
        popups: PopupWebViewController,
        fileChooser: WebFileChooser,
        permissions: WebPermissionMediator,
        fullscreen: WebFullscreenController,
        hostWindow: WebHostWindow,
        onTitleChanged: (String) -> Unit = {}
    ): WebChromeClient {
        return object : WebChromeClient() {

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (!host.acceptsNavigation || view !== host.webView) return
                host.setLoadProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                if (!host.acceptsNavigation || view !== host.webView) return
                title?.let(onTitleChanged)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val message = resultMsg ?: return false
                return host.acceptsNavigation && view === host.webView && popups.open(message, isUserGesture)
            }

            override fun onCloseWindow(window: WebView?) {
                val webView = window?.takeIf { host.active && it === host.webView } ?: return
                popups.close(webView)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                val callback = filePathCallback ?: return false
                val params = fileChooserParams ?: return false
                if (!host.acceptsNavigation || webView !== host.webView) callback.onReceiveValue(null)
                else fileChooser.show(host.webView, callback, params)
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                val closed = callback ?: return
                val content = view?.takeUnless { !host.acceptsNavigation } ?: return closed.onCustomViewHidden()
                fullscreen.show(host.webView, hostWindow, content, closed)
            }

            override fun onHideCustomView() {
                fullscreen.exit(host.webView)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                val permissionRequest = request ?: return
                if (!host.acceptsNavigation) permissionRequest.deny() else permissions.handleRequest(permissionRequest, host.webView)
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                permissions.handleCanceled(request)
            }
        }
    }
}
