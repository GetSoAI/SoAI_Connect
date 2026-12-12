// Server origin and WebView TLS endpoint binding for network/ServerOrigin.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import android.net.Uri
import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object ServerOrigin {

    fun normalize(url: String): String? {
        val uri = try {
            URI(url)
        } catch (exception: Exception) {
            return null
        }
        val scheme = uri.scheme ?: return null
        val host = uri.host ?: return null
        return normalize(scheme, host, uri.port)
    }

    fun normalize(uri: Uri): String? {
        val scheme = uri.scheme ?: return null
        val host = uri.host ?: return null
        return normalize(scheme, host, uri.port)
    }

    fun normalizeTlsEndpoint(url: String): String? {
        val uri = try {
            URI(url)
        } catch (exception: Exception) {
            return null
        }
        if (uri.scheme?.lowercase() !in setOf("https", "wss")) return null
        return normalize("https", uri.host ?: return null, uri.port)
    }

    internal fun normalize(scheme: String, host: String, requestedPort: Int): String? {
        val normalizedScheme = scheme.lowercase()
        val normalizedHost = host.lowercase().removeSurrounding("[", "]")
        if (normalizedHost.isBlank()) return null
        val port = normalizePort(normalizedScheme, requestedPort)
        if (port == -1) return null
        val formattedHost = if (normalizedHost.contains(':')) {
            if (!ipv6Literal.matches(normalizedHost)) return null
            val literal = "http://[$normalizedHost]/".toHttpUrlOrNull()?.host ?: return null
            if (':' !in literal) return null
            "[$literal]"
        } else normalizedHost
        return "$normalizedScheme://$formattedHost:$port"
    }

    internal fun matchesStoredOrigin(current: String, stored: String?): Boolean {
        if (current == stored) return true
        if (stored == null || !ipv6Origin.matches(current) || !ipv6Origin.matches(stored)) return false
        return normalize(current) == (normalize(stored) ?: return false)
    }

    private val ipv6Literal = Regex("[0-9a-fA-F:.]+")
    private val ipv6Origin = Regex("""https?://\[${ipv6Literal.pattern}]:[0-9]{1,5}""")

    fun isSameOrigin(a: Uri, b: Uri): Boolean {
        val originA = normalize(a) ?: return false
        val originB = normalize(b) ?: return false
        return originA == originB
    }

    private fun normalizePort(scheme: String, port: Int): Int {
        if (port != -1) return port.takeIf { it in 1..65535 } ?: -1
        return when (scheme) {
            "http" -> 80
            "https" -> 443
            else -> -1
        }
    }
}
