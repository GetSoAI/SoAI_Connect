// Pop-up WebView dialogs and their lifecycle for web/PopupWebViewController.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.net.Uri
import android.os.Message
import android.view.LayoutInflater
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebView.WebViewTransport
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.soai.android.R
import com.soai.android.databinding.DialogPopupWebviewBinding
import com.soai.android.databinding.PageStatusBinding
import com.soai.android.ui.ContentWindowInsets
import com.soai.android.ui.SoAIWindowSystemBars

class PopupWebViewController(
    private val activity: AppCompatActivity,
    private val serverUri: () -> Uri?,
    private val configureHost: (WebViewHost, WebHostWindow, (String) -> Unit) -> Unit,
    private val onPopupDismissed: (WebView) -> Unit
) {

    private val popups = mutableMapOf<WebView, Popup>()

    fun open(resultMessage: Message, isUserGesture: Boolean): Boolean {
        if (!isUserGesture || activity.isFinishing || activity.isDestroyed) return false
        val transport = resultMessage.obj as? WebViewTransport ?: return false

        val popup = createPopup()
        transport.webView = popup.host.webView
        resultMessage.sendToTarget()
        popup.dialog.show()
        return true
    }

    fun close(webView: WebView) {
        val popup = popups.remove(webView) ?: return
        popup.dialog.setOnDismissListener(null)
        popup.dialog.dismiss()
        onPopupDismissed(webView)
        popup.host.destroy()
    }

    fun dismissAll() {
        popups.keys.toList().forEach(::close)
    }

    fun clearSslPreferences() {
        popups.keys.forEach { webView -> webView.clearSslPreferences() }
    }

    fun pauseAll() {
        popups.values.forEach { popup ->
            popup.host.backNavigation.cancel()
            popup.host.webView.onPause()
        }
    }

    fun resumeAll() {
        popups.keys.forEach { webView -> webView.onResume() }
    }

    fun handleRenderProcessCrash(webView: WebView): Boolean {
        if (webView !in popups) return false
        close(webView)
        return true
    }

    fun applyTheme() {
        popups.values.forEach { popup ->
            popup.host.themeCrossfade.run(requireNotNull(popup.dialog.window), { popup.host.webView }) {
                popup.dialog.context.setTheme(R.style.Theme_SoAI_FullScreenDialog)
                popup.dialog.context.theme.applyStyle(R.style.Theme_SoAI_FullScreenDialog, true)
                val binding = createContent(popup.dialog, popup.binding.toolbar.title)
                popup.host.moveTo(PageStatusBinding.bind(binding.contentContainer))
                popup.binding = binding
            }
        }
    }

    private fun createContent(dialog: ComponentDialog, title: CharSequence?): DialogPopupWebviewBinding {
        val binding = DialogPopupWebviewBinding.inflate(LayoutInflater.from(dialog.context))
        dialog.setContentView(binding.root)
        ContentWindowInsets.applyBottom(binding.contentContainer)
        binding.toolbar.apply {
            if (title != null) this.title = title
            overflowIcon = ContextCompat.getDrawable(dialog.context, R.drawable.ic_overflow_horiz)
            inflateMenu(R.menu.menu_popup)
            setOnMenuItemClickListener { item ->
                if (item.itemId != R.id.menu_close) return@setOnMenuItemClickListener false
                dialog.dismiss()
                true
            }
        }
        return binding
    }

    private fun createPopup(): Popup {
        val dialog = ComponentDialog(activity, R.style.Theme_SoAI_FullScreenDialog)
        val popupBinding = createContent(dialog, null)
        val popupWindow = requireNotNull(dialog.window)
        SoAIWindowSystemBars.hideStatusBar(popupWindow)
        popupWindow.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )

        val host = WebViewHost(
            activity, PageStatusBinding.bind(popupBinding.contentContainer), startsCovered = false
        )
        val popup = Popup(dialog, host, popupBinding)
        val hostWindow = WebHostWindow(popupWindow, dialog.onBackPressedDispatcher)
        configureHost(host, hostWindow) { title ->
            popup.binding.toolbar.title = title.ifBlank { activity.getString(R.string.popup_title) }
        }

        dialog.setOnDismissListener { close(host.webView) }

        dialog.onBackPressedDispatcher.addCallback(dialog) {
            host.handleBack(serverUri()) { dialog.dismiss() }
        }

        popups[host.webView] = popup
        return popup
    }

    private class Popup(val dialog: ComponentDialog, val host: WebViewHost, var binding: DialogPopupWebviewBinding)
}
