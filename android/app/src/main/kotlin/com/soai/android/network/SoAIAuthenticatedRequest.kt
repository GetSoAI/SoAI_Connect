// SPDX-License-Identifier: MIT

package com.soai.android.network

import com.soai.android.web.SoAISessionCookies
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request

object SoAIAuthenticatedRequest {
    private const val CSRF_HEADER_NAME = "X-SoAI-CSRF"

    internal val json = "application/json; charset=utf-8".toMediaType()

    internal fun sessionRequest(serverUrl: String, path: String, cookieHeader: String?): Request.Builder {
        val builder = Request.Builder().url("${serverUrl.trimEnd('/')}/api/v1/webui/$path")
        return applyHeaders(builder, serverUrl, cookieHeader)
    }

    fun applyHeaders(
        builder: Request.Builder,
        serverUrl: String,
        cookieHeader: String?
    ): Request.Builder {
        val origin = requireNotNull(ServerOrigin.normalize(serverUrl)) {
            "Configured server URL has no valid HTTP origin"
        }
        builder.header("Origin", origin)
        cookieHeader?.takeIf { it.isNotBlank() }?.let { cookie ->
            val credentials = SoAISessionCookies.resolve(origin, cookie) ?: return builder
            builder.header("Cookie", cookie)
            credentials.csrf?.let { token ->
                builder.header(CSRF_HEADER_NAME, token)
            }
        }
        return builder
    }
}
