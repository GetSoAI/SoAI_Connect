// Still-image crossfade that covers a window while its theme is replaced for web/ThemeCrossfade.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.webkit.WebView
import androidx.core.animation.doOnEnd
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import com.soai.android.ui.SoAIWindowSystemBars

internal class ThemeCrossfade {
    private var revision = 0L
    private var removeCover: (() -> Unit)? = null

    fun cancel() {
        revision++
        removeCover?.invoke()
        removeCover = null
    }

    fun run(window: Window, webView: () -> WebView, applyContentTheme: () -> Unit) {
        cancel()
        val current = revision
        val decor = window.decorView
        val applyTheme = {
            applyContentTheme()
            SoAIWindowSystemBars.applyTheme(window)
        }
        if (!decor.isAttachedToWindow || decor.windowVisibility != View.VISIBLE || decor.width == 0 || decor.height == 0) {
            applyTheme()
            return
        }
        val originalView = webView()
        val still = createBitmap(decor.width, decor.height)
        try {
            PixelCopy.request(window, still, { result ->
                if (current != revision || !decor.isAttachedToWindow || webView() !== originalView || !originalView.isAttachedToWindow) return@request
                if (result == PixelCopy.SUCCESS) cover(decor, still, webView, applyTheme) else applyTheme()
            }, Handler(Looper.getMainLooper()))
        } catch (exception: IllegalArgumentException) {
            applyTheme()
        }
    }

    private fun cover(decor: View, still: Bitmap, webView: () -> WebView, applyTheme: () -> Unit) {
        val drawable = still.toDrawable(decor.resources)
        drawable.setBounds(0, 0, still.width, still.height)
        val current = revision
        decor.overlay.add(drawable)
        removeCover = { decor.overlay.remove(drawable) }
        applyTheme()
        val reveal = object : Runnable {
            private var started = false

            override fun run() {
                if (started || revision != current) return
                started = true
                fadeOut(drawable, current)
            }
        }
        decor.postDelayed(reveal, PAGE_REDRAW_LIMIT_MILLIS)
        webView().postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                decor.postOnAnimation(reveal)
            }
        })
    }

    private fun fadeOut(drawable: BitmapDrawable, current: Long) {
        ValueAnimator.ofInt(255, 0).apply {
            duration = FADE_MILLIS
            addUpdateListener { animator -> drawable.alpha = animator.animatedValue as Int }
            doOnEnd { if (revision == current) this@ThemeCrossfade.cancel() }
            start()
        }
    }

    private companion object {
        const val FADE_MILLIS = 300L
        const val PAGE_REDRAW_LIMIT_MILLIS = 600L
    }
}
