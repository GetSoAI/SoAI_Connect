// Transport-bound WebUI credential selection for web/SoAISessionCookies.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.webkit.CookieManager
import com.soai.android.network.ServerOrigin

internal object SoAISessionCookies {
    class Credentials(val authentication: String?, val csrf: String?, val header: String?)

    fun current(serverUrl: String, cookies: CookieManager = CookieManager.getInstance()): Credentials? =
        resolve(serverUrl, cookies.getCookie(serverUrl))

    fun hasAuthentication(serverUrl: String, cookieHeader: String?): Boolean =
        authentication(serverUrl, cookieHeader) != null

    fun authentication(serverUrl: String, cookieHeader: String?): String? =
        resolve(serverUrl, cookieHeader)?.authentication

    fun resolve(serverUrl: String, cookieHeader: String?): Credentials? {
        val names = when (ServerOrigin.normalize(serverUrl)?.substringBefore(':')) {
            "http" -> HTTP_COOKIE_NAMES
            "https" -> HTTPS_COOKIE_NAMES
            else -> return null
        }
        var authentication: String? = null
        var csrf: String? = null
        for (part in cookieHeader.orEmpty().split(';')) {
            val value = part.substringAfter('=', "").trim()
            when (part.substringBefore('=').trim()) {
                names.auth -> {
                    if (authentication != null && authentication != value) return null
                    authentication = value
                }
                names.csrf -> {
                    if (csrf != null && csrf != value) return null
                    csrf = value
                }
            }
        }
        return Credentials(authentication?.ifEmpty { null }, csrf?.ifEmpty { null }, cookieHeader)
    }

    private data class CookieNames(val auth: String, val csrf: String)

    private val HTTP_COOKIE_NAMES = CookieNames("soai-http-token", "soai-http-csrf")
    private val HTTPS_COOKIE_NAMES = CookieNames("__Host-soai-token", "__Host-soai-csrf")
}
