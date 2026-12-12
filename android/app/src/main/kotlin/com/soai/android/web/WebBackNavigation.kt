// One outstanding WebUI dismissal request per WebView for web/WebBackNavigation.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

internal class WebBackNavigation(private val now: () -> Long = System::currentTimeMillis) {
    private var pending: Request? = null

    class Request(private val started: Long) {
        private val deadline = started + 2000L
        val script = "Date.now() <= $deadline && document.visibilityState === 'visible' && " +
            "document.dispatchEvent(new Event('core.navigation.back',{cancelable:true}))"

        fun isCurrent(time: Long): Boolean = time in started..deadline
    }

    fun begin(): Request? {
        val time = now()
        if (pending?.isCurrent(time) == true) return null
        return Request(time).also { pending = it }
    }

    fun complete(request: Request, result: String?): Boolean {
        if (pending !== request) return false
        pending = null
        return result == "true" && request.isCurrent(now())
    }

    fun cancel() {
        pending = null
    }
}
