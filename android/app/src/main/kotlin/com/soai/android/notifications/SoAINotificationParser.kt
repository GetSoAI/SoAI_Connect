// Notification records and WebSocket event parsing for notifications/SoAINotificationParser.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import org.json.JSONException
import com.soai.android.network.parseJsonObject
import org.json.JSONObject

object SoAINotificationParser {

    fun parseCreatedEvent(payload: JSONObject): SoAINotificationRecord? {
        val id = payload.optionalString("notification_id") ?: return null
        val type = parseType(payload.optionalString("notification_type")) ?: return null
        return parseRecordBody(payload, id, type)
    }

    internal fun parseUnread(
        body: String, before: SoAINotificationRecord? = null
    ): UnreadNotificationResult.Fetched {
        val root = parseJsonObject(body)
        val array = root.getJSONArray("notifications")
        if (array.length() > SoAINotificationApiClient.UNREAD_LIMIT) throw JSONException("Invalid unread page")
        val records = mutableListOf<SoAINotificationRecord>()
        var previous = before
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val record = parseRecord(item) ?: throw JSONException("Invalid notification record at index $index")
            if (!item.isNull("read_at_ms")) throw JSONException("Read record in unread page")
            if (previous != null && notificationOrder.compare(record, previous) >= 0) throw JSONException("Unordered unread page")
            previous = record
            records.add(record)
        }
        if (records.distinctBy { it.id }.size != records.size) {
            throw JSONException("Invalid unread page")
        }
        fun readCount(name: String): Int? {
            if (!root.has(name)) return null
            return (root.opt(name) as? Int)?.takeIf { it >= records.size }
                ?: throw JSONException("Invalid notification count")
        }
        val total = readCount("total_count")
        val count = readCount("unread_count")
        if (total != null && count != null && count > total) throw JSONException("Inconsistent unread count")
        val hasMore = !root.isNull("next_cursor")
        if (hasMore) {
            val cursor = root.getJSONObject("next_cursor")
            val tail = records.lastOrNull() ?: throw JSONException("Cursor without records")
            if (cursor.opt("id") != tail.id || createdAt(cursor) != tail.createdAtMs) {
                throw JSONException("Invalid unread cursor")
            }
        }
        val complete = !hasMore && (count?.let { it == records.size }
            ?: (root.has("next_cursor") || records.size < SoAINotificationApiClient.UNREAD_LIMIT))
        return UnreadNotificationResult.Fetched(records, complete, hasMore, count)
    }

    fun parseMarkedReadIds(payload: JSONObject): List<String>? {
        val ids = payload.optJSONArray("notification_ids") ?: return null
        val result = linkedSetOf<String>()
        for (index in 0 until ids.length()) {
            val value = ids.opt(index) as? String ?: return null
            normalizedNotificationId(value)?.let(result::add)
        }
        return result.toList()
    }

    private fun createdAt(source: JSONObject): Long? = when (val value = source.opt("created_at_ms")) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it > 0L }

    internal fun parseRecord(item: JSONObject): SoAINotificationRecord? {
        val id = item.optionalString("id") ?: return null
        val type = parseType(item.optionalString("type")) ?: return null
        return parseRecordBody(item, id, type)
    }

    private fun parseRecordBody(
        source: JSONObject,
        id: String,
        type: SoAINotificationType
    ): SoAINotificationRecord? {
        val title = source.optJSONObject("title")?.let { parseText(it) } ?: return null
        val message = source.optJSONObject("message")?.let { parseText(it) } ?: return null
        val createdAtMs = createdAt(source) ?: return null
        val link = if (source.isNull("link")) null else source.optJSONObject("link")?.let(::parseLink) ?: return null
        return SoAINotificationRecord(
            id = id,
            createdAtMs = createdAtMs,
            type = type,
            title = title,
            message = message,
            link = link
        )
    }

    private fun parseText(value: JSONObject): SoAINotificationText? {
        return when (value.optionalString("text_type")) {
            "text" -> SoAINotificationText(
                text = value.optionalString("text") ?: return null,
                template = null,
                params = emptyMap()
            )
            "template" -> SoAINotificationText(
                text = null,
                template = value.optionalString("template") ?: return null,
                params = if (!value.has("params")) emptyMap() else
                    value.optJSONObject("params")?.let(::parseParams) ?: return null
            )
            else -> null
        }
    }

    private fun parseParams(value: JSONObject): Map<String, String>? {
        val result = linkedMapOf<String, String>()
        val names = value.names() ?: return result
        for (index in 0 until names.length()) {
            val key = names.optString(index).trim()
            val text = value.optionalString(key) ?: return null
            if (key.isBlank() || result.put(key, text) != null) return null
        }
        return result
    }

    private fun parseLink(value: JSONObject): SoAINotificationLink? {
        val type = value.optionalString("link_type") ?: return null
        val linkValue = value.optionalString("value") ?: return null
        if (type !in setOf("url", "conversation", "automation_run")) return null
        return SoAINotificationLink(type = type, value = linkValue)
    }

    private fun parseType(value: String?): SoAINotificationType? {
        return when (value) {
            "info" -> SoAINotificationType.INFO
            "success" -> SoAINotificationType.SUCCESS
            "warning" -> SoAINotificationType.WARNING
            "error" -> SoAINotificationType.ERROR
            else -> null
        }
    }
}
