// SPDX-License-Identifier: MIT

package com.soai.android.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException

class SoAISessionApi(
    private val httpClient: OkHttpClient,
    private val cookieHeader: String
) {
    suspend fun logout(serverUrl: String): SessionActionResult {
        val request = buildLogoutRequest(serverUrl, cookieHeader)
        return executeSessionAction(httpClient, request)
    }

    suspend fun renameCurrentDevice(
        serverUrl: String,
        deviceId: String,
        deviceLabel: String
    ): SessionActionResult {
        val payload = JSONObject()
            .put("device_id", deviceId)
            .put("device_label", deviceLabel)
            .toString()
            .toRequestBody(SoAIAuthenticatedRequest.json)
        val request = SoAIAuthenticatedRequest.sessionRequest(serverUrl, "sessions/current", cookieHeader)
            .patch(payload).build()
        return executeSessionAction(httpClient, request)
    }

    internal suspend fun inspectSession(serverUrl: String, deviceId: String): SessionState {
        val request = SoAIAuthenticatedRequest.sessionRequest(serverUrl, "sessions", cookieHeader).build()
        return try {
            executeHttpCall(httpClient, request) { response ->
                when (response.code) {
                    401 -> SessionState.Revoked
                    200 -> readBoundedBody(response, MAX_SESSION_LIST_BYTES)?.let { parseCurrentSession(it, deviceId) }
                        ?: SessionState.Unknown
                    else -> SessionState.Unknown
                }
            }
        } catch (_: IOException) {
            SessionState.Unknown
        }
    }

    companion object {
        private const val MAX_SESSION_LIST_BYTES = 16L * 1024L * 1024L
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

        fun buildLogoutRequest(serverUrl: String, cookieHeader: String?): Request {
            return SoAIAuthenticatedRequest.sessionRequest(serverUrl, "auth/logout", cookieHeader)
                .post(EMPTY_BODY).build()
        }
    }
}

internal sealed interface SessionState {
    data object Unknown : SessionState
    data object Revoked : SessionState
    data class Active(val label: String?) : SessionState
}

internal fun parseCurrentSession(body: String, deviceId: String): SessionState {
    return try {
        var current: SessionState.Active? = null
        JsonSyntax(body).forEachObjectInArray("sessions", maximumRecordChars = 512 * 1024) { session ->
            val selected = session.opt("current") as? Boolean ?: throw JSONException("Invalid current flag")
            if (selected) {
                if (current != null || session.opt("device_id") != deviceId) throw JSONException("Ambiguous session")
                current = SessionState.Active(session.opt("device_label") as? String)
            }
        }
        current ?: SessionState.Unknown
    } catch (_: JSONException) {
        SessionState.Unknown
    }
}
