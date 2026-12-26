// Interruptible opacity transitions shared by page and overlay views for web/ViewFade.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.view.View
import android.view.animation.PathInterpolator

internal object ViewFade {
    private const val SHOW_MILLIS = 250L
    private const val HIDE_MILLIS = 200L
    private val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun show(view: View, animated: Boolean = true, riseDistance: Float = 0f) {
        view.animate().cancel()
        if (!animated) {
            view.alpha = 1f
            view.translationY = 0f
            view.visibility = View.VISIBLE
            return
        }
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.translationY = riseDistance
            view.visibility = View.VISIBLE
        }
        view.animate().alpha(1f).translationY(0f).setDuration(SHOW_MILLIS).setInterpolator(interpolator)
            .withEndAction(null)
    }

    fun hide(view: View, animated: Boolean = true, hiddenVisibility: Int = View.GONE, onHidden: () -> Unit = {}) {
        view.animate().cancel()
        if (!animated || view.visibility != View.VISIBLE) {
            view.visibility = hiddenVisibility
            onHidden()
            return
        }
        view.animate().alpha(0f).setDuration(HIDE_MILLIS).setInterpolator(interpolator).withEndAction {
            view.visibility = hiddenVisibility
            onHidden()
        }
    }
}
