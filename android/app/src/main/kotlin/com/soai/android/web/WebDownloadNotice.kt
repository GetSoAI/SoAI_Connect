// Delayed download progress and completion messages for web/WebDownloadNotice.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.os.SystemClock
import android.text.format.Formatter
import android.webkit.WebView
import com.google.android.material.snackbar.Snackbar
import com.soai.android.R
import java.text.NumberFormat

internal class WebDownloadNotice {
    private var owner: WebView? = null
    private var request: WebDownloadMessage.Request? = null
    private var snackbar: Snackbar? = null
    val showingProgress: Boolean get() = snackbar?.isShownOrQueued == true
    private var cancelDownload: () -> Unit = {}
    private var receivedBytes = 0L
    private var updatedAt = 0L
    private val show = Runnable { showSnackbar() }

    fun showWhenSlow(owner: WebView, request: WebDownloadMessage.Request, onCancel: () -> Unit) {
        hide()
        this.owner = owner
        this.request = request
        cancelDownload = onCancel
        receivedBytes = 0L
        owner.postDelayed(show, SHOW_DELAY_MILLIS)
    }

    fun showProgress(receivedBytes: Long) {
        this.receivedBytes = receivedBytes
        val now = SystemClock.uptimeMillis()
        if (now - updatedAt < UPDATE_INTERVAL_MILLIS) return
        updatedAt = now
        progressText()?.let { text -> snackbar?.setText(text) }
    }

    fun hide() {
        owner?.removeCallbacks(show)
        snackbar?.dismiss()
        snackbar = null
        owner = null
        request = null
        cancelDownload = {}
    }

    private fun showSnackbar() {
        val view = owner ?: return
        val text = progressText() ?: return
        val cancel = cancelDownload
        snackbar = Snackbar.make(view, text, Snackbar.LENGTH_INDEFINITE)
            .setAction(R.string.cancel) { cancel() }
            .also(Snackbar::show)
    }

    private fun progressText(): String? {
        val context = owner?.context ?: return null
        val current = request ?: return null
        val total = current.size
        val progress = if (total != null && total > 0L) {
            NumberFormat.getPercentInstance().format(receivedBytes.toDouble() / total)
        } else {
            Formatter.formatShortFileSize(context, receivedBytes)
        }
        return context.getString(R.string.download_progress, current.name, progress)
    }

    private companion object {
        const val SHOW_DELAY_MILLIS = 700L
        const val UPDATE_INTERVAL_MILLIS = 250L
    }
}
