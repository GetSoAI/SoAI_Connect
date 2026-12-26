// Live and catch-up notification ordering for notifications/SoAINotificationStreamCoordinator.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

internal class SoAINotificationStreamCoordinator(
    private val seenStore: SoAINotificationSeenStore,
    private val deliver: (SoAINotificationRecord) -> Boolean
) {

    private enum class SnapshotMode { CATCH_UP, SYNCED, CLEAR_PENDING }

    private var snapshotMode = SnapshotMode.CATCH_UP
    private val unannouncedIds = mutableSetOf<String>()
    private val bufferedCreated = linkedMapOf<String, SoAINotificationRecord>()
    private val suppressedIds = mutableSetOf<String>()
    private var seenBeforeSync = seenStore.snapshot().toSet()
    private var liveDeliveryEnabled = false
    private var bufferedBeforeClear = emptySet<String>()
    private var displayedBeforeSync = emptySet<String>()

    @Synchronized
    fun onCreated(record: SoAINotificationRecord) {
        if (!liveDeliveryEnabled || record.id in bufferedBeforeClear) {
            if (!suppressed(record)) bufferedCreated.putIfAbsent(record.id, record)
        } else {
            deliverLive(record)
        }
    }

    @Synchronized
    fun suppress(ids: Collection<String>, onOverflow: () -> Unit = {}): List<String> {
        val normalized = normalizedNotificationIds(ids)
        if (normalized.isEmpty()) return emptyList()
        suppressedIds.addAll(normalized)
        if (suppressedIds.size > SoAINotificationApiClient.UNREAD_LIMIT) {
            suppressedIds.retainAll(suppressedIds.toList().takeLast(SoAINotificationApiClient.UNREAD_LIMIT).toSet())
            onOverflow()
        }
        val removed = normalized.toSet()
        unannouncedIds.removeAll(removed)
        bufferedCreated.keys.removeAll(removed)
        bufferedBeforeClear = bufferedBeforeClear - removed
        seenStore.rememberSuppressed(removed)
        return normalized
    }

    @Synchronized
    fun invalidateUnread() {
        if (snapshotMode == SnapshotMode.SYNCED) snapshotMode = SnapshotMode.CLEAR_PENDING
        bufferedBeforeClear = bufferedCreated.keys.toSet()
    }

    @Synchronized
    fun beginSync(displayed: Set<String>): Set<String> {
        seenBeforeSync = seenStore.snapshot().toSet()
        displayedBeforeSync = displayed
        return displayed + bufferedBeforeClear
    }

    fun reconcile(
        snapshot: UnreadNotificationResult.Fetched,
        serverUrl: String,
        cancel: (Collection<String>) -> Unit
    ) {
        val baseline = seenStore.shouldBaseline(serverUrl)
        cancel(settledElsewhere(snapshot.records, baseline, snapshot.complete, snapshot.olderDisplayed))
        onUnreadFetched(snapshot.records, baseline, snapshot.complete, snapshot.olderDisplayed,
            baselineServer = serverUrl.takeIf { baseline })
    }

    @Synchronized
    fun onUnreadFetched(
        records: List<SoAINotificationRecord>,
        baseline: Boolean,
        complete: Boolean = records.size < SoAINotificationApiClient.UNREAD_LIMIT,
        olderConfirmed: Set<String> = emptySet(),
        baselineServer: String? = null
    ) {
        val confirmed = records.mapTo(mutableSetOf()) { it.id } + olderConfirmed
        bufferedBeforeClear = bufferedBeforeClear - confirmed
        if (complete) {
            bufferedCreated.keys.removeAll(bufferedBeforeClear)
            bufferedBeforeClear = emptySet()
        }
        unannouncedIds.retainAll(confirmed)
        val unread = records.filterNot(::suppressed).distinctBy { it.id }
            .sortedWith(notificationOrder)
        val firstKnown = historyBoundary(unread)
        val reconcileOnly = snapshotMode == SnapshotMode.CLEAR_PENDING
        val remembered = mutableListOf<String>()
        for ((index, record) in unread.withIndex()) {
            if (!seenStore.isSeen(record.id)) {
                val pending = bufferedCreated.remove(record.id) != null || seenStore.needsDelivery(record.id)
                if (pending || (index >= firstKnown && !baseline && !reconcileOnly)) {
                    if (!post(record)) continue
                } else if (reconcileOnly && index >= firstKnown) {
                    unannouncedIds.add(record.id)
                }
            }
            remembered.add(record.id)
        }
        seenStore.snapshot().filterTo(remembered) { it !in seenBeforeSync && it !in suppressedIds && it !in confirmed }
        seenStore.remember(remembered, refreshOrder = true, baselineServer = baselineServer)
        snapshotMode = SnapshotMode.SYNCED
    }

    private fun historyBoundary(unread: List<SoAINotificationRecord>): Int {
        if (seenBeforeSync.size < SoAINotificationApiClient.UNREAD_LIMIT) return -1
        val overlap = unread.map { it.id }.filter { it in seenBeforeSync }
        if (overlap.size < 2 || seenBeforeSync.filter(overlap.toSet()::contains) != overlap) return -1
        return unread.indexOfFirst { it.id == overlap.first() }
    }

    @Synchronized
    fun needsConfirmation(unread: List<SoAINotificationRecord>): Boolean {
        if (unread.size != SoAINotificationApiClient.UNREAD_LIMIT || seenBeforeSync.size < unread.size) return false
        val latest = seenBeforeSync.lastOrNull() ?: return false
        return snapshotMode != SnapshotMode.CLEAR_PENDING && latest !in suppressedIds &&
            unread.none { it.id == latest } && unread.any { it.id in seenBeforeSync }
    }

    @Synchronized
    fun settledElsewhere(
        unread: List<SoAINotificationRecord>,
        baseline: Boolean,
        complete: Boolean = unread.size < SoAINotificationApiClient.UNREAD_LIMIT,
        olderDisplayed: Set<String> = emptySet()
    ): List<String> {
        if (!complete) return emptyList()
        val unreadIds = unread.mapTo(mutableSetOf()) { record -> record.id }
        val candidates = if (baseline) displayedBeforeSync else seenBeforeSync + displayedBeforeSync
        return candidates.filterNot { it in unreadIds || it in olderDisplayed }
    }

    @Synchronized
    fun completeInitialSync() {
        liveDeliveryEnabled = true
        val drained = bufferedCreated.values.filterNot { it.id in bufferedBeforeClear }
        bufferedCreated.keys.retainAll(bufferedBeforeClear)
        drained.forEach(::deliverLive)
    }

    private fun suppressed(record: SoAINotificationRecord): Boolean =
        record.id in suppressedIds

    private fun deliverLive(record: SoAINotificationRecord) {
        if (suppressed(record) || (!unannouncedIds.remove(record.id) && seenStore.isSeen(record.id))) return
        if (post(record)) seenStore.remember(record.id)
    }

    private fun post(record: SoAINotificationRecord): Boolean {
        if (deliver(record)) return true
        seenStore.rejectDelivery(record.id)
        return false
    }
}
