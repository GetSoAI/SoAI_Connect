// SPDX-License-Identifier: MIT

package com.soai.android.notifications

interface SoAINotificationSeenStorage {
    var notificationBaselineServerUrl: String?
    var notificationSeenIds: List<String>
}

class SoAINotificationSeenStore(private val storage: SoAINotificationSeenStorage) {

    private val lock = Any()
    private val seenIds: LinkedHashSet<String> = LinkedHashSet(storage.notificationSeenIds)

    fun shouldBaseline(serverUrl: String): Boolean {
        return storage.notificationBaselineServerUrl != serverUrl
    }

    fun markBaseline(serverUrl: String) {
        storage.notificationBaselineServerUrl = serverUrl
    }

    fun isSeen(id: String): Boolean {
        return synchronized(lock) { seenIds.contains(id) }
    }

    fun remember(id: String) {
        remember(listOf(id))
    }

    fun remember(ids: Collection<String>, refreshOrder: Boolean = false) {
        val normalized = ids.map { id -> id.trim() }.filter { id -> id.isNotBlank() }
        if (normalized.isEmpty()) return
        synchronized(lock) {
            if (!refreshOrder && seenIds.containsAll(normalized)) return
            val previous = seenIds.toList()
            if (refreshOrder) seenIds.removeAll(normalized.toSet())
            seenIds.addAll(normalized)
            while (seenIds.size > MAX_SEEN_IDS) seenIds.remove(seenIds.first())
            val updated = seenIds.toList()
            if (previous != updated) storage.notificationSeenIds = updated
        }
    }

    fun snapshot(): List<String> {
        return synchronized(lock) { seenIds.toList() }
    }

    companion object {
        private const val MAX_SEEN_IDS = 500
    }
}
