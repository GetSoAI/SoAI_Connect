// HTML fullscreen overlay, system bars and Back handling for web/WebFullscreenController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.soai.android.ui.SoAIWindowSystemBars

class WebFullscreenController {
    private class Presentation(
        val owner: WebView,
        val hostWindow: WebHostWindow,
        val overlay: FrameLayout,
        val closed: WebChromeClient.CustomViewCallback,
        val back: OnBackPressedCallback
    )

    private var presentation: Presentation? = null

    fun show(owner: WebView, hostWindow: WebHostWindow, content: View, closed: WebChromeClient.CustomViewCallback) {
        if (presentation != null) {
            closed.onCustomViewHidden()
            return
        }
        val overlay = FrameLayout(owner.context).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            visibility = View.GONE
            addView(content, fillParent())
        }
        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = exit(owner)
        }
        presentation = Presentation(owner, hostWindow, overlay, closed, back)
        (hostWindow.window.decorView as ViewGroup).addView(overlay, fillParent())
        hostWindow.backDispatcher.addCallback(back)
        WindowCompat.getInsetsController(hostWindow.window, hostWindow.window.decorView)
            .hide(WindowInsetsCompat.Type.systemBars())
        ViewFade.show(overlay)
        content.requestFocus()
    }

    fun exit(owner: WebView) {
        val current = presentation?.takeIf { active -> active.owner === owner } ?: return
        presentation = null
        current.back.remove()
        current.closed.onCustomViewHidden()
        val window = current.hostWindow.window
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.navigationBars())
        SoAIWindowSystemBars.hideStatusBar(window)
        ViewFade.hide(current.overlay) {
            current.overlay.removeAllViews()
            (current.overlay.parent as? ViewGroup)?.removeView(current.overlay)
        }
        owner.requestFocus()
    }

    private fun fillParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )
}
