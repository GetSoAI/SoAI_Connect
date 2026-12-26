// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import com.soai.android.network.parseJsonArray
import org.json.JSONException

internal fun decodeNotificationIds(value: Any?): List<String>? {
    if (value == null) return emptyList()
    if (value !is String) return null
    val array = try {
        parseJsonArray(value)
    } catch (_: JSONException) {
        return null
    }
    if (array.length() > SoAINotificationApiClient.UNREAD_LIMIT) return null
    val ids = normalizedNotificationIds(List(array.length()) { array.opt(it) as? String ?: return null })
    return ids.takeIf { it.distinct().size == array.length() }
}

interface SoAINotificationSeenStorage {
    val notificationBaselineServerUrl: String?
    val notificationSeenIds: List<String>?
    fun saveNotificationHistory(ids: List<String>, baselineServer: String? = null)
}

internal fun normalizedNotificationId(value: String): String? = value.trim().ifEmpty { null }

internal fun normalizedNotificationIds(ids: Collection<String>): List<String> =
    ids.mapNotNull(::normalizedNotificationId)

internal class SoAINotificationSeenStore(private val storage: SoAINotificationSeenStorage) {

    private val initial = storage.notificationSeenIds
    val historyValid = initial != null
    private val seenIds = LinkedHashSet(initial.orEmpty())

    private val displaced = linkedSetOf<String>()
    private val rejected = linkedSetOf<String>()

    @Synchronized
    fun needsDelivery(id: String): Boolean = id in rejected

    @Synchronized
    fun rejectDelivery(id: String) {
        rejected.add(id)
        if (rejected.size > MAX_SEEN_IDS) rejected.remove(rejected.first())
        displaced.remove(id)
        if (seenIds.remove(id) && historyValid) storage.saveNotificationHistory(seenIds.toList())
    }

    fun shouldBaseline(serverUrl: String): Boolean = storage.notificationBaselineServerUrl != serverUrl

    @Synchronized
    fun isSeen(id: String): Boolean = id in seenIds || id in displaced

    @Synchronized
    fun rememberSuppressed(ids: Set<String>) {
        rejected.removeAll(ids)
        remember(ids.filterNot(seenIds::contains).take((MAX_SEEN_IDS - seenIds.size).coerceAtLeast(0)))
    }

    fun remember(id: String) {
        remember(listOf(id))
    }

    @Synchronized
    fun remember(ids: Collection<String>, refreshOrder: Boolean = false, baselineServer: String? = null) {
        val normalized = normalizedNotificationIds(ids).toSet()
        if (normalized.isEmpty() && baselineServer == null) return
        rejected.removeAll(normalized)
        if (baselineServer == null && !refreshOrder && seenIds.containsAll(normalized)) return
        val previous = seenIds.toList()
        if (refreshOrder) seenIds.removeAll(normalized)
        seenIds.addAll(normalized)
        while (seenIds.size > MAX_SEEN_IDS) {
            val oldest = seenIds.first()
            seenIds.remove(oldest)
            if (oldest in previous) displaced.add(oldest)
        }
        displaced.removeAll(seenIds)
        while (displaced.size > MAX_SEEN_IDS) displaced.remove(displaced.first())
        val updated = seenIds.toList()
        if (historyValid && (baselineServer != null || previous != updated)) storage.saveNotificationHistory(updated, baselineServer)
    }

    @Synchronized
    fun snapshot(): List<String> = seenIds.toList()

    companion object {
        private const val MAX_SEEN_IDS = SoAINotificationApiClient.UNREAD_LIMIT
    }
}
