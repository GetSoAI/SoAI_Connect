// Typed account-action outcomes for network/SessionActionResult.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import com.soai.android.web.WebPageFailure
import com.soai.android.R
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException

sealed interface SessionActionResult {
    data object Success : SessionActionResult
    data class Failure(val messageResource: Int, val traceId: String? = null, val code: String? = null) : SessionActionResult
}

internal suspend fun executeSessionAction(client: OkHttpClient, request: Request): SessionActionResult {
    return try {
        executeHttpCall(client, request) { response ->
            if (response.code == 204) {
                return@executeHttpCall if (readBoundedBody(response, 0L) == "") SessionActionResult.Success
                    else SessionActionResult.Failure(R.string.session_action_failed)
            }
            val body = readBoundedBody(response, 64L * 1024L)
            val payload = try {
                body?.let(::parseJsonObject)
            } catch (_: JSONException) {
                null
            }
            if (response.code == 200 && payload != null && !payload.has("error") &&
                !(payload.opt("message") as? String).isNullOrBlank()
            ) SessionActionResult.Success
            else {
                val error = payload?.optJSONObject("error")
                fun reference(name: String) = error?.optString(name)?.takeIf(SAFE_REFERENCE::matches)
                SessionActionResult.Failure(sessionFailureResource(response.code), reference("trace_id"), reference("code"))
            }
        }
    } catch (exception: IOException) {
        SessionActionResult.Failure(WebPageFailure.networkMessageResource(exception))
    }
}

private val SAFE_REFERENCE = Regex("[A-Za-z0-9_-]{1,128}")

internal fun sessionFailureResource(statusCode: Int): Int {
    return when (statusCode) {
        400, 409, 422 -> R.string.session_action_rejected
        404 -> R.string.session_action_missing
        401, 403, 429, in 500..599 -> WebPageFailure.httpMessageResource(statusCode)
        else -> R.string.session_action_failed
    }
}
