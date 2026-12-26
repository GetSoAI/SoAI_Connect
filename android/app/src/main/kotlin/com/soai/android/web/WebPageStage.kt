// Main-page presentation stages and commit tracking for web/WebPageStage.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

internal enum class WebPageStage { LOADING, CONTENT, COVERED, FAILED }

internal class WebPageStageTracker(initialStage: WebPageStage) {
    var stage = initialStage
        private set
    var navigationPending = false
        private set

    var canDismissCover = false
        private set

    var verificationRequired = false
        private set

    fun onVerified() {
        verificationRequired = false
    }

    fun onNavigationStarted() {
        if (verificationRequired) return
        canDismissCover = false
        if (stage == WebPageStage.COVERED) stage = WebPageStage.FAILED
        navigationPending = true
    }

    fun onContentReady(): Boolean {
        if (!navigationPending) return false
        navigationPending = false
        stage = WebPageStage.CONTENT
        return true
    }

    fun onFailed(retainContent: Boolean = false, recoverable: Boolean = false) {
        if (retainContent && !recoverable) verificationRequired = true
        val committed = !navigationPending && (stage == WebPageStage.CONTENT || stage == WebPageStage.COVERED)
        canDismissCover = retainContent && committed && recoverable && (stage == WebPageStage.CONTENT || canDismissCover)
        stage = if (retainContent && committed) WebPageStage.COVERED else WebPageStage.FAILED
        navigationPending = false
    }

    fun restoreVerifiedContent(): Boolean {
        if (stage != WebPageStage.COVERED) return false
        canDismissCover = false
        onVerified()
        stage = WebPageStage.CONTENT
        return true
    }

    fun onSessionDiscarded() {
        canDismissCover = false
        navigationPending = false
        stage = WebPageStage.LOADING
    }
}
