// Window and Back ownership for a WebView host in web/WebHostWindow.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.view.Window
import androidx.activity.OnBackPressedDispatcher

class WebHostWindow(
    val window: Window,
    val backDispatcher: OnBackPressedDispatcher
)
