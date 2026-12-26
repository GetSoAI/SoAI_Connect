// Page route extraction and server URL composition for web/WebPageRoute.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import com.soai.android.network.ServerOrigin

internal object WebPageRoute {
    private const val SIGN_IN_ROUTE = "login"

    fun resumable(pageUrl: String?, serverUrl: String?): String? {
        if (pageUrl == null || serverUrl == null) return null
        val origin = ServerOrigin.normalize(serverUrl) ?: return null
        if (ServerOrigin.normalize(pageUrl.substringBefore('#')) != origin) return null
        val route = pageUrl.substringAfter('#', "").ifBlank { null } ?: return null
        val page = route.substringBefore('?').substringBefore('/')
        return route.takeIf { page != SIGN_IN_ROUTE }
    }

    fun url(serverUrl: String, route: String?): String {
        if (route.isNullOrBlank()) return serverUrl
        return "${serverUrl.substringBefore("#").trimEnd('/')}#$route"
    }
}
