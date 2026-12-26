// Loading, retry and failure presentation above a WebView for web/WebPageStatus.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.os.SystemClock
import android.view.View
import androidx.core.view.isVisible
import com.soai.android.R
import com.soai.android.databinding.PageStatusBinding

internal class WebPageStatus(private val binding: PageStatusBinding) {
    private val showSpinner = Runnable { ViewFade.show(binding.loadingSpinner) }
    private val showSlowNotice = Runnable { ViewFade.show(binding.loadingNotice) }
    private var retryStartedAt: Long? = null
    private var pendingFailure: Runnable? = null
    private var progressShown = false

    var retrying = false
        private set

    fun setRetryAction(onRetry: () -> Unit) {
        binding.retryButton.setOnClickListener { onRetry() }
    }

    fun showLoading(animated: Boolean) {
        cancelPendingFailure()
        ViewFade.show(binding.pageCover, animated)
        if (binding.pageFailure.isVisible) {
            ViewFade.hide(binding.pageFailure, animated)
            stopRetrying(animated)
        }
        if (binding.loadingSpinner.isVisible) return
        cancelLoadingNotices()
        binding.root.postDelayed(showSpinner, SPINNER_DELAY_MILLIS)
        binding.root.postDelayed(showSlowNotice, SLOW_NOTICE_DELAY_MILLIS)
    }

    fun showRetrying(animated: Boolean) {
        if (retrying) return
        cancelPendingFailure()
        retrying = true
        retryStartedAt = SystemClock.uptimeMillis()
        ViewFade.hide(binding.retryButton, animated, View.INVISIBLE)
        ViewFade.show(binding.retrySpinner, animated)
    }

    fun showFailure(message: String, recoversAutomatically: Boolean, animated: Boolean) {
        cancelPendingFailure()
        val elapsed = retryStartedAt?.let { startedAt -> SystemClock.uptimeMillis() - startedAt }
        if (animated && elapsed != null && elapsed < MINIMUM_RETRY_MILLIS) {
            val failure = Runnable { settleFailure(message, recoversAutomatically, true) }
            pendingFailure = failure
            binding.root.postDelayed(failure, MINIMUM_RETRY_MILLIS - elapsed)
            return
        }
        settleFailure(message, recoversAutomatically, animated)
    }

    fun showContent(animated: Boolean) {
        cancelLoadingNotices()
        cancelPendingFailure()
        ViewFade.hide(binding.pageCover, animated) { resetCover() }
    }

    fun showProgress(progress: Int) {
        if (!progressShown) {
            progressShown = true
            binding.pageProgress.setProgressCompat(0, false)
            binding.pageProgress.show()
        }
        binding.pageProgress.setProgressCompat(progress.coerceAtLeast(INITIAL_PROGRESS), true)
    }

    fun hideProgress() {
        if (!progressShown) return
        progressShown = false
        binding.pageProgress.hide()
    }

    fun release() {
        cancelLoadingNotices()
        cancelPendingFailure()
    }

    private fun settleFailure(message: String, recoversAutomatically: Boolean, animated: Boolean) {
        pendingFailure = null
        cancelLoadingNotices()
        ViewFade.hide(binding.loadingSpinner, animated)
        ViewFade.hide(binding.loadingNotice, animated)
        if (binding.errorText.text.toString() != message) binding.errorText.text = message
        binding.recoveryNotice.isVisible = recoversAutomatically
        stopRetrying(animated)
        ViewFade.show(binding.pageFailure, animated, binding.root.resources.getDimension(R.dimen.page_status_rise))
        ViewFade.show(binding.pageCover, animated)
    }

    private fun stopRetrying(animated: Boolean) {
        retrying = false
        retryStartedAt = null
        ViewFade.hide(binding.retrySpinner, animated, View.INVISIBLE)
        ViewFade.show(binding.retryButton, animated)
    }

    private fun resetCover() {
        ViewFade.hide(binding.loadingSpinner, false)
        ViewFade.hide(binding.loadingNotice, false)
        ViewFade.hide(binding.pageFailure, false)
        stopRetrying(false)
    }

    private fun cancelLoadingNotices() {
        binding.root.removeCallbacks(showSpinner)
        binding.root.removeCallbacks(showSlowNotice)
    }

    private fun cancelPendingFailure() {
        pendingFailure?.let(binding.root::removeCallbacks)
        pendingFailure = null
    }

    private companion object {
        const val SPINNER_DELAY_MILLIS = 300L
        const val SLOW_NOTICE_DELAY_MILLIS = 8_000L
        const val MINIMUM_RETRY_MILLIS = 600L
        const val INITIAL_PROGRESS = 8
    }
}
