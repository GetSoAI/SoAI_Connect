// WebView session data and certificate-decision cleanup for web/WebViewDataCleaner.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import com.soai.android.SoAIApplication
import com.soai.android.data.AppPreferences
import com.soai.android.network.SessionCertificateTrust
import java.io.File

internal interface WebSessionDataOwner {
    fun onSessionDataClearing()
    fun onCertificateClearing()
}

object WebViewDataCleaner {
    private val webViews = mutableSetOf<WebView>()
    private val sessionOwners = mutableSetOf<WebSessionDataOwner>()
    private val cleanupCallbacks = mutableListOf<() -> Unit>()
    internal var sessionCleanupInProgress = false
        private set

    fun register(webView: WebView) {
        webViews.add(webView)
    }

    fun unregister(webView: WebView) {
        webViews.remove(webView)
    }

    internal fun registerSessionOwner(owner: WebSessionDataOwner) {
        sessionOwners.add(owner)
    }

    internal fun unregisterSessionOwner(owner: WebSessionDataOwner) {
        sessionOwners.remove(owner)
    }

    internal fun clearCertificateDecisions() {
        sessionOwners.toList().forEach { it.onCertificateClearing() }
        webViews.toList().forEach { it.clearSslPreferences() }
    }

    fun clearCache() {
        val application = SoAIApplication.instance
        val existing = webViews.firstOrNull()
        val target = existing ?: WebView(application)
        try {
            target.clearCache(true)
            AppPreferences.getInstance(application).webCachePopulated = false
        } finally {
            if (existing == null) target.destroy()
        }
    }

    fun clearSessionData(onComplete: (() -> Unit)? = null) {
        if (onComplete != null) cleanupCallbacks.add(onComplete)
        if (sessionCleanupInProgress) return
        sessionCleanupInProgress = true
        sessionOwners.toList().forEach { owner -> owner.onSessionDataClearing() }
        SessionCertificateTrust.clear()
        clearCache()
        webViews.toList().forEach { webView ->
            webView.clearHistory()
            webView.clearFormData()
            webView.clearSslPreferences()
        }
        WebStorage.getInstance().deleteAllData()
        CameraCaptureFiles.deleteAll(File(SoAIApplication.instance.cacheDir, CameraCaptureFiles.DIRECTORY))
        val cookieManager = CookieManager.getInstance()
        cookieManager.removeAllCookies {
            cookieManager.flush()
            sessionCleanupInProgress = false
            val callbacks = cleanupCallbacks.toList()
            cleanupCallbacks.clear()
            callbacks.forEach { callback -> runWhenSessionDataReady(callback) }
        }
    }

    fun runWhenSessionDataReady(action: () -> Unit) {
        if (sessionCleanupInProgress) {
            cleanupCallbacks.add(action)
        } else {
            action()
        }
    }
}
