// Page download ownership, saving and progress for web/WebDownloadController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.util.Log
import android.webkit.WebView
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.network.ServerOrigin
import com.soai.android.ui.LifecycleDialogRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class WebDownloadController(
    private val activity: AppCompatActivity,
    private val prefs: () -> AppPreferences,
    private val launchSaveScreen: (Intent) -> Unit,
    private val showMessage: (String) -> Unit
) {
    private class Transfer(
        val owner: WebView,
        val reply: JavaScriptReplyProxy,
        val request: WebDownloadMessage.Request
    ) {
        val stream = WebDownloadTransfer(request)
    }

    private val storage by lazy { WebDownloadFile(activity.applicationContext, prefs()) }
    private val notice = WebDownloadNotice()
    private var transfer: Transfer? = null

    private val dialogs = LifecycleDialogRegistry(activity)
    private var recovering = false
    var pickerPending = false

    fun discardUnfinished() {
        prefs().unfinishedDownloadUri?.let { recover(it.toUri()) }
    }

    private fun recover(
        destination: Uri,
        cleanup: DownloadCleanup = DownloadCleanup.ACKNOWLEDGE,
        reportUnconfirmed: Boolean = true
    ) {
        if (recovering || transfer != null) return
        recovering = true
        storageScope.launch {
            var pending = cleanup
            val cleared = try {
                storageAccess.withLock {
                    if (!storage.isPending(destination)) return@launch
                    withContext(Dispatchers.IO) {
                        pending = pending.afterRemoval { storage.removePartial(destination) }
                        pending == DownloadCleanup.ACKNOWLEDGE && storage.complete(destination)
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: RuntimeException) {
                Log.e(TAG, "Cannot settle download destination", failure)
                false
            } finally {
                recovering = false
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (cleared) {
                if (reportUnconfirmed) showMessage(activity.getString(R.string.download_unconfirmed))
                return@launch
            }
            val delete = pending == DownloadCleanup.REMOVE_PARTIAL
            val prompt = MaterialAlertDialogBuilder(activity)
                .setMessage(if (delete) R.string.download_cleanup_failed else R.string.session_action_failed)
                .setPositiveButton(R.string.retry) { _, _ -> recover(destination, pending, reportUnconfirmed) }
            if (delete) prompt.setNegativeButton(R.string.ok) { _, _ -> recover(destination, reportUnconfirmed = false) }
            dialogs.show(prompt)
        }
    }

    @SuppressLint("RequiresFeature")
    fun attach(host: WebViewHost) {
        val webView = host.webView
        val origin = prefs().serverUrl?.let(ServerOrigin::normalize)
        if (origin == null || REQUIRED_FEATURES.any { feature -> !WebViewFeature.isFeatureSupported(feature) }) {
            webView.setDownloadListener { _, _, _, _, _ ->
                announce(webView, activity.getString(R.string.download_requires_webview_update))
            }
            return
        }
        val origins = setOf(origin)
        WebViewCompat.addWebMessageListener(webView, CHANNEL, origins) { view, message, _, isMainFrame, reply ->
            if (isMainFrame && host.acceptsNavigation && webView.isAttachedToWindow) receive(view, message, reply)
        }
        val script = activity.resources.openRawResource(R.raw.web_download).bufferedReader().use { reader -> reader.readText() }
        WebViewCompat.addDocumentStartJavaScript(webView, script, origins)
    }

    fun handleResult(result: ActivityResult) {
        val active = transfer.takeIf { pickerPending }
        pickerPending = false
        val data = result.data
        val destination = data?.data
        if (result.resultCode != AppCompatActivity.RESULT_OK) {
            active?.let(::cancel)
            return
        }
        if (active == null || destination == null) {
            active?.let(::cancel)
            if (!activity.isDestroyed && !activity.isFinishing) showMessage(activity.getString(R.string.download_interrupted))
            return
        }
        if (data.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0 ||
            !storage.validDestination(destination) || !reply(active, "preparing")
        ) {
            reject(active)
            return
        }
        storageScope.launch {
            val outcome = try {
                storageAccess.withLock { if (transfer === active) save(active, destination) else DownloadOutcome.INTERRUPTED }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.e(TAG, "Download cleanup failed", failure)
                DownloadOutcome.INTERRUPTED
            }
            val saved = outcome == DownloadOutcome.SAVED
            if (transfer !== active && !activity.isFinishing && !activity.isDestroyed && outcome == DownloadOutcome.INTERRUPTED) {
                showMessage(activity.getString(R.string.download_interrupted))
            }
            if (transfer === active) {
                releaseTransfer()
                if (!activity.isDestroyed && !activity.isFinishing) {
                    if (!saved) reply(active, CANCEL)
                    val message = when (outcome) {
                        DownloadOutcome.SAVED -> activity.getString(R.string.download_saved, active.request.name)
                        DownloadOutcome.UNCONFIRMED -> activity.getString(R.string.download_unconfirmed)
                        else -> activity.getString(R.string.download_storage_failed, active.request.name)
                    }
                    announce(active.owner, message)
                }
            }
            if (!activity.isDestroyed && !activity.isFinishing && !saved && storage.isPending(destination)) {
                recover(destination, outcome.cleanup, reportUnconfirmed = false)
            }
        }
    }

    private suspend fun save(active: Transfer, destination: Uri): DownloadOutcome {
        var reserved = false
        var partial = false
        var finished = false
        try {
            withContext(Dispatchers.IO) { storage.reserve(destination) }
            reserved = true
            if (transfer === active) {
                finished = withContext(Dispatchers.IO) {
                    val output = storage.open(destination)
                    partial = true
                    active.stream.writeTo(output) { count ->
                        withContext(Dispatchers.Main.immediate) { acknowledge(active, count) }
                    }
                }
                if (finished) {
                    partial = false
                    if (withContext(Dispatchers.IO) { storage.complete(destination) }) return DownloadOutcome.SAVED
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Log.w(TAG, "Unable to store a download", failure)
        }
        if (!reserved) return DownloadOutcome.INTERRUPTED
        if (finished) return DownloadOutcome.UNCONFIRMED
        return withContext(Dispatchers.IO) {
            if (partial && !storage.removePartial(destination)) return@withContext DownloadOutcome.PARTIAL
            if (!storage.complete(destination)) {
                Log.w(TAG, "Download permission or reservation still pending")
            }
            DownloadOutcome.INTERRUPTED
        }
    }

    private fun acknowledge(active: Transfer, count: Int): Boolean {
        if (transfer !== active || !active.stream.ready(count)) return false
        if (count == 0) notice.showWhenSlow(active.owner, active.request) { cancel(active) }
        else notice.showProgress(active.stream.written)
        return reply(active, CONTINUE)
    }

    fun cancelFor(owner: WebView) {
        transfer?.takeIf { it.owner === owner }?.let(::cancel)
    }

    private fun receive(view: WebView, message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        if (activity.isDestroyed || activity.isFinishing) return
        val active = transfer?.takeIf { it.owner === view && it.reply === reply }
        if (message.type == WebMessageCompat.TYPE_ARRAY_BUFFER) {
            if (active != null && !active.stream.offer(message.arrayBuffer)) reject(active)
            return
        }
        val received = WebDownloadMessage.parse(message.data)
        val matching = active?.takeIf { it.request.id == received?.id }
        when (received) {
            is WebDownloadMessage.Request -> begin(Transfer(view, reply, received))
            is WebDownloadMessage.Finished -> {
                if (matching != null && !matching.stream.finish(received.size)) reject(matching)
                else if (matching != null) notice.hide()
            }
            is WebDownloadMessage.Failed -> {
                if (matching != null) reject(matching) else if (active == null) fail(view, received.name)
            }
            is WebDownloadMessage.Busy -> announceBusy(view)
            null -> {
                active?.let(::reject)
                Log.w(TAG, "Rejected malformed download message")
            }
        }
    }

    private fun begin(requested: Transfer) {
        if (transfer != null || pickerPending || recovering || storageAccess.isLocked) {
            reply(requested, CANCEL)
            announceBusy(requested.owner)
            return
        }
        prefs().unfinishedDownloadUri?.let { destination ->
            reply(requested, CANCEL)
            recover(destination.toUri())
            return
        }
        transfer = requested
        pickerPending = true
        try {
            launchSaveScreen(WebDownloadFile.createIntent(requested.request.name))
            if (!reply(requested, "choosing")) reject(requested)
        } catch (failure: RuntimeException) {
            pickerPending = false
            Log.w(TAG, "Unable to choose a download destination", failure)
            reject(requested)
        }
    }

    private fun reject(active: Transfer) {
        if (cancel(active)) fail(active.owner, active.request.name)
    }

    private fun cancel(active: Transfer): Boolean {
        if (transfer !== active || !active.stream.cancel()) return false
        releaseTransfer()
        reply(active, CANCEL)
        return true
    }

    private fun releaseTransfer() {
        transfer = null
        notice.hide()
    }

    private fun announceBusy(owner: WebView) {
        if (!notice.showingProgress) announce(owner, activity.getString(R.string.download_already_running))
    }

    private fun fail(owner: WebView, name: String) {
        announce(owner, activity.getString(R.string.download_failed, name))
    }

    private fun announce(owner: WebView, message: String) {
        if (owner.isAttachedToWindow) Snackbar.make(owner, message, Snackbar.LENGTH_LONG).show()
        else showMessage(message)
    }

    @SuppressLint("RequiresFeature")
    private fun reply(active: Transfer, type: String): Boolean = try {
        active.reply.postMessage(JSONObject().put("type", type).put("id", active.request.id).toString())
        true
    } catch (failure: RuntimeException) {
        Log.w(TAG, "Download page is no longer available", failure)
        false
    }

    private companion object {
        const val TAG = "WebDownloadController"
        const val CHANNEL = "soaiConnectDownloads"
        const val CONTINUE = "continue"
        const val CANCEL = "cancel"
        val REQUIRED_FEATURES = listOf(
            WebViewFeature.WEB_MESSAGE_LISTENER,
            WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER,
            WebViewFeature.DOCUMENT_START_SCRIPT
        )
        val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val storageAccess = Mutex()
    }
}
