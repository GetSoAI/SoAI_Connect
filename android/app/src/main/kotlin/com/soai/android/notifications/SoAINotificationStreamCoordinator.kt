// SPDX-License-Identifier: MIT

package com.soai.android.notifications

class SoAINotificationStreamCoordinator(private val seenStore: SoAINotificationSeenStore) {

    private val lock = Any()
    private val bufferedCreated = mutableListOf<SoAINotificationRecord>()
    private val suppressedIds = mutableSetOf<String>()
    private val seenBeforeSync = seenStore.snapshot().toSet()
    private var initialSyncComplete = false
    private var clearBarrierMs = 0L

    fun onCreated(record: SoAINotificationRecord): List<SoAINotificationRecord> {
        return synchronized(lock) {
            if (!initialSyncComplete) {
                bufferedCreated.add(record)
                emptyList()
            } else if (shouldPostLocked(record)) {
                listOf(record)
            } else {
                emptyList()
            }
        }
    }

    fun suppress(ids: Collection<String>): List<String> {
        val normalized = ids.map { id -> id.trim() }.filter { id -> id.isNotBlank() }
        if (normalized.isEmpty()) return emptyList()
        synchronized(lock) {
            suppressedIds.addAll(normalized)
            bufferedCreated.removeAll { record -> record.id in normalized }
            seenStore.remember(normalized)
        }
        return normalized
    }

    fun clearAll(clearAtMs: Long): List<String> {
        return synchronized(lock) {
            clearBarrierMs = clearBarrierMs.coerceAtLeast(clearAtMs)
            val knownIds = (seenStore.snapshot() + bufferedCreated.map { record -> record.id }).distinct()
            suppressedIds.addAll(knownIds)
            seenStore.remember(knownIds)
            bufferedCreated.clear()
            knownIds
        }
    }

    fun onUnreadFetched(records: List<SoAINotificationRecord>, baseline: Boolean): List<SoAINotificationRecord> {
        return synchronized(lock) {
            val ordered = records.sortedWith(compareBy({ it.createdAtMs }, { it.id }))
            val bufferedIds = if (baseline) bufferedCreated.mapTo(mutableSetOf()) { it.id } else emptySet()
            val unread = ordered.filterNot { it.id in bufferedIds }.distinctBy { it.id }
            val pending = if (baseline) emptyList() else unread.filterNot(::blocked)
            val liveIds = seenStore.snapshot().filterNot { it in seenBeforeSync || it in suppressedIds }
            seenStore.remember(unread.map { it.id } + liveIds, refreshOrder = true)
            pending
        }
    }

    fun completeInitialSync(): List<SoAINotificationRecord> {
        return synchronized(lock) {
            initialSyncComplete = true
            val drained = bufferedCreated.toList()
            bufferedCreated.clear()
            drained.filter { record -> shouldPostLocked(record) }
        }
    }

    private fun blocked(record: SoAINotificationRecord): Boolean =
        record.createdAtMs <= clearBarrierMs || record.id in suppressedIds || seenStore.isSeen(record.id)

    private fun shouldPostLocked(record: SoAINotificationRecord): Boolean {
        val post = !blocked(record)
        seenStore.remember(record.id)
        return post
    }
}
