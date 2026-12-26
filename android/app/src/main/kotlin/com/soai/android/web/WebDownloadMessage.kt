// Validated messages from the page download script for web/WebDownloadMessage.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import org.json.JSONException
import com.soai.android.network.parseJsonObject

internal sealed interface WebDownloadMessage {
    val id: Int

    data class Request(override val id: Int, val name: String, val size: Long?) : WebDownloadMessage
    data class Finished(override val id: Int, val size: Long) : WebDownloadMessage
    data class Failed(override val id: Int, val name: String) : WebDownloadMessage
    data class Busy(override val id: Int) : WebDownloadMessage

    companion object {
        private const val MAXIMUM_MESSAGE_LENGTH = 8_192

        fun parse(text: String?): WebDownloadMessage? {
            if (text == null || text.length > MAXIMUM_MESSAGE_LENGTH) return null
            return try {
                val message = parseJsonObject(text)
                val id = (message.opt("id") as? Int)?.takeIf { it > 0 } ?: return null
                val size = when (val value = message.opt("size")) {
                    is Int -> value.toLong()
                    is Long -> value
                    else -> null
                }
                when (message.getString("type")) {
                    "request" -> Request(
                        id,
                        WebDownloadFile.safeName(message.opt("name") as? String ?: return null),
                        (size?.takeIf { it >= -1L } ?: return null).takeUnless { it == -1L }
                    )
                    "finish" -> Finished(id, size?.takeIf { it >= 0 } ?: return null)
                    "failed" -> Failed(id, WebDownloadFile.safeName(message.optString("name")))
                    "busy" -> Busy(id)
                    else -> null
                }
            } catch (_: JSONException) {
                null
            }
        }
    }
}
