// System bar visibility and theme colors for ui/SoAIWindowSystemBars.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.content.res.Configuration
import android.view.Window
import androidx.core.content.withStyledAttributes
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

internal object SoAIWindowSystemBars {

    fun hideStatusBar(window: Window) {
        WindowCompat.enableEdgeToEdge(window)
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowInsetsController.hide(WindowInsetsCompat.Type.statusBars())
        matchNavigationIcons(window)
    }

    fun applyTheme(window: Window) {
        window.context.withStyledAttributes(attrs = intArrayOf(android.R.attr.windowBackground)) {
            window.setBackgroundDrawable(getDrawable(0))
        }
        matchNavigationIcons(window)
    }

    private fun matchNavigationIcons(window: Window) {
        val nightMode = window.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars =
            nightMode != Configuration.UI_MODE_NIGHT_YES
    }
}
