// Main-frame WebView failure presentation for web/WebPageFailure.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.webkit.WebViewClient
import com.soai.android.R
import com.soai.android.network.isTlsVerificationFailure
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object WebPageFailure {
    fun networkMessageResource(failure: IOException): Int {
        return when {
            failure is UnknownHostException -> R.string.page_error_address
            failure is InterruptedIOException -> R.string.page_error_timeout
            isTlsVerificationFailure(failure) -> R.string.page_error_certificate
            else -> R.string.page_error_connection
        }
    }

    fun messageResource(errorCode: Int?, networkAvailable: Boolean): Int {
        return when (errorCode) {
            WebViewClient.ERROR_HOST_LOOKUP ->
                if (networkAvailable) R.string.page_error_address else R.string.page_error_connection
            WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_IO, WebViewClient.ERROR_UNKNOWN -> R.string.page_error_connection
            WebViewClient.ERROR_TIMEOUT -> R.string.page_error_timeout
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> R.string.page_error_certificate
            WebViewClient.ERROR_AUTHENTICATION -> R.string.page_error_authentication
            WebViewClient.ERROR_UNSUPPORTED_SCHEME, WebViewClient.ERROR_BAD_URL -> R.string.error_invalid_address
            else -> R.string.error_loading_page
        }
    }

    fun httpMessageResource(statusCode: Int): Int {
        return when (statusCode) {
            401 -> R.string.page_error_authentication
            403 -> R.string.page_error_access
            404 -> R.string.page_error_missing
            408 -> R.string.page_error_timeout
            429 -> R.string.page_error_busy
            in 500..599 -> R.string.page_error_server
            else -> R.string.error_loading_page
        }
    }

    fun isRecoverable(messageResource: Int): Boolean = messageResource in RECOVERABLE_MESSAGES

    private val RECOVERABLE_MESSAGES = setOf(
        R.string.page_error_address,
        R.string.page_error_connection,
        R.string.page_error_timeout,
        R.string.page_error_busy,
        R.string.page_error_server
    )
}

internal class WebPageLoadState {
    private var failureResource: Int? = null
    private data class EarlyFailure(val url: String, val message: Int, val retryAfterMillis: Long?)
    private var earlyFailure: EarlyFailure? = null

    private var currentUrl: String? = null
    private var awaitingStart = false

    fun request(url: String? = null) {
        earlyFailure = null
        currentUrl = document(url)
        awaitingStart = true
        failureResource = null
    }

    fun onStarted(url: String? = null, reportFailure: (Int, Long?) -> Unit = { _, _ -> }): Boolean {
        val started = document(url)
        if (awaitingStart && currentUrl != null && currentUrl != started) return false
        awaitingStart = false
        if (currentUrl != null && started != currentUrl) failureResource = null
        currentUrl = started
        val pending = earlyFailure
        earlyFailure = null
        if (pending != null && pending.url == started) {
            failureResource = pending.message
            reportFailure(pending.message, pending.retryAfterMillis)
        }
        return failureResource == null
    }

    fun accepts(url: String?): Boolean =
        !awaitingStart && (currentUrl == null || document(url) == currentUrl)

    private fun document(url: String?): String? = url?.substringBefore('#')?.let {
        it.toHttpUrlOrNull()?.toString() ?: it
    }

    fun onFailure(messageResource: Int, url: String? = null, retryAfterMillis: Long? = null): Boolean {
        val failed = document(url)
        if (failed != null && currentUrl != null && failed != currentUrl) {
            if (!awaitingStart) earlyFailure = EarlyFailure(failed, messageResource, retryAfterMillis)
            return false
        }
        if (failed != null) currentUrl = failed
        failureResource = messageResource
        return true
    }

    fun onFinished(): Int? {
        val completedFailure = failureResource
        failureResource = null
        return completedFailure
    }
}
