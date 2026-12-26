// Lifecycle-bound server certificate approval and identity checks for ui/ServerTrustController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.net.http.SslError
import android.util.Log
import android.webkit.SslErrorHandler
import android.webkit.WebView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.network.CertificateSummary
import com.soai.android.network.CertificateUtils
import com.soai.android.network.HttpClientFactory
import com.soai.android.network.HttpClientRelease
import com.soai.android.network.ServerCertificatePin
import com.soai.android.network.ServerConnection
import com.soai.android.network.ServerIdentityException
import com.soai.android.network.ServerOrigin
import com.soai.android.network.ServerUnavailableException
import com.soai.android.network.SessionCertificateTrust
import com.soai.android.network.unapprovedServerCertificate
import com.soai.android.network.verify
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.WebPageFailure
import com.soai.android.web.WebViewHost
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal class ServerTrustController(
    private val activity: AppCompatActivity,
    private val prefs: AppPreferences,
    private val showMessage: (String) -> Unit
) {
    private data class PendingTrust(
        val host: WebViewHost,
        val origin: String,
        val connection: ServerConnection,
        val summary: CertificateSummary,
        val approve: () -> Unit,
        val cancel: () -> Unit,
        val pageApproval: Boolean = false
    )

    private val pending = ArrayDeque<PendingTrust>()
    private val certificateRejectedHosts = mutableSetOf<WebView>()
    private var verification: Job? = null
    private var dialog: AlertDialog? = null
    private var hostResumed = false
    private var destroyed = false

    fun resetSessionTrust() {
        SessionCertificateTrust.clear()
        certificateRejectedHosts.clear()
        cancelAllPending()
    }

    fun onHostResumed() {
        hostResumed = true
        showNextPrompt()
    }

    fun onHostPaused() {
        hostResumed = false
    }

    suspend fun preparePageLoad(host: WebViewHost, openingNotification: Boolean): Boolean {
        certificateRejectedHosts.remove(host.webView)
        val connection = prefs.connection()
        val origin = connection?.let { ServerOrigin.normalize(it.url) }
        if (connection == null || origin == null) {
            val message = if (prefs.hasInvalidSavedPin()) R.string.ssl_error_saved_certificate else R.string.error_invalid_address
            host.showError(activity.getString(message), retainContent = true)
            return false
        }
        fun current() = connection == prefs.connection() && !destroyed && !activity.isFinishing &&
            !activity.isDestroyed && host.active
        val summary = try {
            unapprovedServerCertificate(connection.url, HttpClientFactory.createPinnedRest(connection), connection)
                ?.let(CertificateUtils::summarize)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: ServerIdentityException) {
            if (!current()) return false
            host.showError(activity.getString(R.string.server_identity_mismatch), retainContent = true)
            return false
        } catch (exception: IOException) {
            if (!current()) return false
            val messageResource = WebPageFailure.networkMessageResource(exception)
            val recoverable = WebPageFailure.isRecoverable(messageResource)
            if (host.hasLivePage && recoverable && !openingNotification) showMessage(activity.getString(messageResource))
            else host.showError(
                activity.getString(messageResource), recoverable,
                (exception as? ServerUnavailableException)?.retryAfterMillis, retainContent = true
            )
            return false
        } catch (exception: Exception) {
            if (!current()) return false
            Log.e(TAG, "Page certificate inspection failed", exception)
            host.showError(activity.getString(R.string.ssl_error_unavailable_certificate), retainContent = true)
            return false
        }
        if (!current()) return false
        if (summary == null || ServerCertificatePin.matchesFingerprint(summary.sha256Hex, connection.fingerprint)) return true
        return suspendCancellableCoroutine { continuation ->
            pending.addLast(PendingTrust(host, origin, connection, summary,
                approve = { if (continuation.isActive) continuation.resume(true) },
                cancel = { if (continuation.isActive) continuation.resume(false) }, pageApproval = true))
            continuation.invokeOnCancellation { activity.runOnUiThread { cancelFor(host.webView) } }
            showNextPrompt()
        }
    }

    fun handleSslError(host: WebViewHost, handler: SslErrorHandler, error: SslError) {
        if (destroyed || activity.isFinishing || activity.isDestroyed) {
            handler.cancel()
            return
        }
        val configuredUrl = prefs.serverUrl
        val origin = configuredUrl?.let(ServerOrigin::normalize)
        if (configuredUrl == null || origin != ServerOrigin.normalizeTlsEndpoint(error.url)) {
            handler.cancel()
            host.showError(activity.getString(R.string.ssl_error_wrong_origin), retainContent = true)
            return
        }
        val connection = prefs.connection()
        val summary = CertificateUtils.summarize(error.certificate)
        if (origin == null || connection == null || summary == null) {
            handler.cancel()
            host.showError(activity.getString(R.string.ssl_error_unavailable_certificate), retainContent = true)
            return
        }
        if (ServerCertificatePin.matchesFingerprint(summary.sha256Hex, connection.fingerprint)) {
            handler.proceed()
            return
        }
        if (host.webView in certificateRejectedHosts) {
            handler.cancel()
            return
        }
        pending.addLast(PendingTrust(host, origin, connection, summary, handler::proceed, handler::cancel))
        showNextPrompt()
    }

    fun cancelFor(webView: WebView, keepPageApproval: Boolean = false) {
        certificateRejectedHosts.remove(webView)
        val removed = pending.filter { request ->
            request.host.webView === webView && !(keepPageApproval && request.pageApproval)
        }
        if (removed.isEmpty()) return
        val displayedRequestRemoved = pending.first() === removed.first()

        pending.removeAll(removed.toSet())
        removed.forEach { request -> request.cancel() }
        if (displayedRequestRemoved) {
            dismissPrompt()
            showNextPrompt()
        }
    }

    fun destroy() {
        destroyed = true
        certificateRejectedHosts.clear()
        cancelAllPending()
    }

    private fun dismissPrompt() {
        val active = verification
        verification = null
        active?.cancel()
        dialog?.setOnCancelListener(null)
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
    }

    private fun cancelAllPending() {
        dismissPrompt()
        while (pending.isNotEmpty()) pending.removeFirst().cancel()
    }

    private fun showNextPrompt() {
        if (dialog != null || verification != null || pending.isEmpty() || destroyed) return
        if (activity.isFinishing || activity.isDestroyed) {
            cancelAllPending()
            return
        }
        if (!hostResumed) return
        val request = pending.first()
        if (!request.host.active || request.connection != prefs.connection()) {
            removeMatching(request).forEach { it.cancel() }
            showNextPrompt()
            return
        }
        val hasApprovedPin = request.connection.fingerprint != null
        val details = activity.getString(
            R.string.certificate_details,
            request.origin,
            request.summary.subjectName,
            request.summary.issuerName,
            CertificateUtils.formatHexFingerprint(request.summary.sha256Hex)
        )
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(if (hasApprovedPin) R.string.certificate_changed_title else R.string.untrusted_certificate_title)
            .setMessage(details)
            .setPositiveButton(R.string.trust_once) { _, _ -> acceptMatching(request, false) }
            .setNeutralButton(R.string.trust_always) { _, _ -> acceptMatching(request, true) }
            .setNegativeButton(R.string.cancel) { _, _ -> rejectMatching(request) }
            .setOnCancelListener { rejectMatching(request) }
            .setOnDismissListener { dismissed ->
                if (dialog !== dismissed) return@setOnDismissListener
                dialog = null
                showNextPrompt()
            }
            .show()
    }

    private fun retainCurrentVerification(request: PendingTrust): Boolean {
        if (request !in pending || destroyed) return false
        if (request.host.active && !activity.isFinishing && !activity.isDestroyed && request.connection == prefs.connection()) {
            return true
        }
        removeMatching(request).forEach { it.cancel() }
        return false
    }

    private fun acceptMatching(request: PendingTrust, persist: Boolean) {
        if (request !in pending || !request.host.active || destroyed || verification != null) return
        verification = activity.lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val proposed = request.connection.copy(fingerprint = request.summary.sha256Hex)
            try {
                val client = HttpClientFactory.createPinnedRest(proposed)
                try {
                    proposed.verify(client)
                } finally {
                    HttpClientRelease.release(client)
                }
                if (retainCurrentVerification(request)) applyTrust(request, persist)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: IOException) {
                if (!retainCurrentVerification(request)) return@launch
                val message = if (failure is ServerIdentityException) R.string.server_identity_mismatch
                    else WebPageFailure.networkMessageResource(failure)
                rejectMatching(request, message)
            } finally {
                if (verification === coroutineContext[Job]) {
                    verification = null
                    showNextPrompt()
                }
            }
        }
        verification?.start()
    }

    private fun applyTrust(request: PendingTrust, persist: Boolean) {
        if (persist) {
            prefs.saveTrustedServerCertificate(request.origin, request.connection.instanceId, request.summary.sha256Hex)
            SessionCertificateTrust.clear()
        } else {
            SessionCertificateTrust.remember(request.origin, request.connection.instanceId, request.summary.sha256Hex)
        }
        SoAINotificationServiceController.restart(activity)
        val matching = removeMatching(request)
        matching.map { it.host.webView }.distinct().forEach { it.clearSslPreferences() }
        matching.forEach { it.approve() }
    }

    private fun rejectMatching(request: PendingTrust, message: Int = R.string.ssl_error_blocked) {
        removeMatching(request).forEach {
            certificateRejectedHosts.add(it.host.webView)
            it.cancel()
            it.host.showError(activity.getString(message), WebPageFailure.isRecoverable(message), retainContent = true)
        }
    }

    private fun removeMatching(request: PendingTrust): List<PendingTrust> {
        val matching = pending.filter {
            it.connection == request.connection && ServerCertificatePin.matchesFingerprint(
                it.summary.sha256Hex,
                request.summary.sha256Hex
            )
        }
        pending.removeAll(matching.toSet())
        return matching
    }

    companion object {
        private const val TAG = "ServerTrustController"
    }
}
