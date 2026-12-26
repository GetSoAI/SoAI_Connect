// Main-dispatcher WebSocket lifecycle and unread reconciliation for notifications/SoAINotificationConnection.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.os.SystemClock
import android.util.Log
import com.soai.android.network.ReconnectBackoff
import com.soai.android.network.RecoverySchedule
import com.soai.android.network.retryAfterMillis
import com.soai.android.network.isTlsVerificationFailure
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import com.soai.android.network.parseJsonObject

internal class SoAINotificationConnection(
    private val apiClient: SoAINotificationApiClient,
    private val seenStore: SoAINotificationSeenStore,
    deliver: (SoAINotificationRecord) -> Boolean,
    private val onCancelled: (Collection<String>) -> Unit,
    private val onStatus: (NotificationConnectionStatus) -> Unit,
    private val displayedIds: () -> Set<String> = { emptySet() },
    private val isCurrent: () -> Boolean = { true },
    private val unreadSchedule: RecoverySchedule? = null,
    private val clockMillis: () -> Long = SystemClock::elapsedRealtime
) {
    var retryAfterMillis: Long? = null
        private set
    private var deliveryFailed = false
    private val coordinator = SoAINotificationStreamCoordinator(seenStore) { record ->
        deliver(record).also { delivered ->
            if (!delivered) {
                deliveryFailed = true
                onStatus(NotificationConnectionStatus.CATCH_UP_FAILED)
            }
        }
    }
    private var phase = SocketPhase.HANDSHAKE
    private var malformedPayloadLogged = false

    private val refresh = Channel<Unit>(Channel.CONFLATED)

    private var syncRevision = 0L

    fun requestSync() {
        if (phase != SocketPhase.OPEN) return
        syncRevision++
        refresh.trySend(Unit)
    }

    private val schedule = unreadSchedule ?: RecoverySchedule(clockMillis)
    private var readyAtMillis: Long? = null

    private fun recordLifetime() {
        readyAtMillis?.let { connectionLifetimeMillis = (clockMillis() - it).coerceAtLeast(0L) }
        readyAtMillis = null
    }

    var connectionLifetimeMillis = 0L
        private set

    suspend fun run(
        webSocketFactory: WebSocket.Factory,
        networkChanges: ReceiveChannel<Unit>,
        listenerAllowed: suspend () -> Boolean
    ): SessionConnectionOutcome? = coroutineScope {
        val finished = CompletableDeferred<SessionConnectionOutcome>()
        val ready = CompletableDeferred<Unit>()
        if (!isCurrent() || !listenerAllowed()) return@coroutineScope null
        val webSocket = webSocketFactory.newWebSocket(
            apiClient.buildWebSocketRequest(),
            listener(this, finished, ready)
        )
        try {
            launch {
                delay(30_000L)
                if (phase == SocketPhase.HANDSHAKE) {
                    disconnected(finished)
                    finished.complete(SessionConnectionOutcome.RECONNECT)
                }
            }
            var outcome: SessionConnectionOutcome? = null
            while (isActive && outcome == null && listenerAllowed()) {
                outcome = withTimeoutOrNull(30_000L) {
                    select {
                        finished.onAwait { it }
                        networkChanges.onReceive { SessionConnectionOutcome.NETWORK_CHANGED }
                    }
                }
            }
            outcome
        } finally {
            recordLifetime()
            phase = SocketPhase.RELEASED
            refresh.cancel()
            webSocket.cancel()
            coroutineContext.cancelChildren()
        }
    }

    private fun listener(
        scope: CoroutineScope,
        finished: CompletableDeferred<SessionConnectionOutcome>,
        ready: CompletableDeferred<Unit>
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (phase != SocketPhase.HANDSHAKE || !isCurrent()) return@launch
                phase = SocketPhase.OPEN
                onStatus(NotificationConnectionStatus.CATCHING_UP)
                val subscribed = withTimeoutOrNull(45_000L) { ready.await() } != null
                if (phase != SocketPhase.OPEN || finished.isCompleted) return@launch
                if (subscribed) {
                    requestSync()
                    for (signal in refresh) {
                        if (phase != SocketPhase.OPEN || finished.isCompleted || !isCurrent()) return@launch
                        reconcileUnread(finished)
                    }
                } else {
                    disconnected(finished)
                    finished.complete(SessionConnectionOutcome.RECONNECT)
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            scope.launch {
                if (phase == SocketPhase.OPEN && isCurrent()) handleMessage(webSocket, text, ready)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(SessionClosePolicy.replyCode(code), reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            scope.launch {
                if (!disconnected(finished)) return@launch
                if (SessionClosePolicy.indicatesAuthenticationLoss(code)) {
                    confirmSession(finished)
                } else {
                    finished.complete(SessionConnectionOutcome.RECONNECT)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, failure: Throwable, response: Response?) {
            scope.launch {
                if (!disconnected(finished)) return@launch
                when {
                    !isCurrent() -> finished.complete(SessionConnectionOutcome.RECONNECT)
                    isTlsVerificationFailure(failure) -> {
                        onStatus(NotificationConnectionStatus.CERTIFICATE_APPROVAL_REQUIRED)
                        finished.complete(SessionConnectionOutcome.RECONNECT)
                    }
                    response?.code == 403 -> {
                        onStatus(NotificationConnectionStatus.ACCESS_DENIED)
                        finished.complete(SessionConnectionOutcome.RECONNECT)
                    }
                    response?.code == 429 || response?.code == 503 -> {
                        retryAfterMillis = retryAfterMillis(response.header("Retry-After"))
                        finished.complete(SessionConnectionOutcome.RECONNECT)
                    }
                    failure is IOException -> confirmSession(finished)
                    else -> {
                        Log.e(TAG, "Unexpected notification WebSocket failure", failure)
                        finished.complete(SessionConnectionOutcome.FAILED)
                    }
                }
            }
        }
    }

    private fun disconnected(finished: CompletableDeferred<SessionConnectionOutcome>): Boolean {
        if (phase == SocketPhase.ENDED || phase == SocketPhase.RELEASED || finished.isCompleted) return false
        recordLifetime()
        phase = SocketPhase.ENDED
        if (isCurrent()) onStatus(NotificationConnectionStatus.RECONNECTING)
        return true
    }

    private suspend fun confirmSession(finished: CompletableDeferred<SessionConnectionOutcome>) {
        val probe = if (isCurrent()) apiClient.probeAuthentication() else null
        if (probe == null || !isCurrent()) {
            finished.complete(SessionConnectionOutcome.RECONNECT)
            return
        }
        when (probe) {
            AuthenticationProbe.Rejected -> onStatus(NotificationConnectionStatus.SIGN_IN_REQUIRED)
            AuthenticationProbe.AccessDenied -> onStatus(NotificationConnectionStatus.ACCESS_DENIED)
            AuthenticationProbe.CertificateRequired -> onStatus(NotificationConnectionStatus.CERTIFICATE_APPROVAL_REQUIRED)
            is AuthenticationProbe.Unavailable -> retryAfterMillis = probe.retryAfterMillis
            AuthenticationProbe.Authenticated -> Unit
        }
        finished.complete(SessionClosePolicy.outcomeAfterAuthenticationProbe(probe))
    }

    private suspend fun reconcileUnread(finished: CompletableDeferred<SessionConnectionOutcome>) {
        var backoffMillis = ReconnectBackoff.INITIAL_MILLIS
        onStatus(NotificationConnectionStatus.CATCHING_UP)
        val revision = syncRevision
        fun active() = phase == SocketPhase.OPEN && !finished.isCompleted && isCurrent()
        if (!seenStore.historyValid) {
            coordinator.completeInitialSync()
            onStatus(NotificationConnectionStatus.CATCH_UP_FAILED)
            return
        }
        while (active()) {
            val remaining = schedule.remainingWaitMillis()
            if (remaining > 0) {
                coordinator.completeInitialSync()
                delay(remaining)
            }
            if (!active() || revision != syncRevision) return
            deliveryFailed = false
            val displayed = coordinator.beginSync(displayedIds())
            val result = apiClient.fetchUnread(displayed, ::active) { records ->
                revision == syncRevision && coordinator.needsConfirmation(records) && active()
            }
            if (!active()) return
            if (result is UnreadNotificationResult.Failed) {
                if (result.failure == NotificationCatchUpFailure.SUPERSEDED) return
                schedule.retryAfter(result.retryAfterMillis)
            }
            if (revision != syncRevision && (result !is UnreadNotificationResult.Failed ||
                    result.failure != NotificationCatchUpFailure.AUTHENTICATION_REQUIRED)
            ) {
                return
            }
            val newest = when (result) {
                is UnreadNotificationResult.Fetched -> result
                is UnreadNotificationResult.Failed -> result.newest
            }
            if (newest != null) coordinator.reconcile(newest, apiClient.server.url, onCancelled)
            when (result) {
                is UnreadNotificationResult.Fetched -> {
                    coordinator.completeInitialSync()
                    val unresolved = !result.covers(displayed)
                    onStatus(if (unresolved || deliveryFailed) NotificationConnectionStatus.CATCH_UP_FAILED else NotificationConnectionStatus.CONNECTED)
                    return
                }
                is UnreadNotificationResult.Failed -> {
                    onStatus(when (result.failure) {
                        NotificationCatchUpFailure.SUPERSEDED -> return
                        NotificationCatchUpFailure.TRANSIENT -> NotificationConnectionStatus.CATCHING_UP
                        NotificationCatchUpFailure.AUTHENTICATION_REQUIRED -> NotificationConnectionStatus.SIGN_IN_REQUIRED
                        NotificationCatchUpFailure.ACCESS_DENIED -> NotificationConnectionStatus.ACCESS_DENIED
                        NotificationCatchUpFailure.CERTIFICATE_APPROVAL_REQUIRED -> NotificationConnectionStatus.CERTIFICATE_APPROVAL_REQUIRED
                        NotificationCatchUpFailure.INVALID_RESPONSE -> NotificationConnectionStatus.CATCH_UP_FAILED
                    })
                    if (result.failure == NotificationCatchUpFailure.AUTHENTICATION_REQUIRED) {
                        finished.complete(SessionConnectionOutcome.AUTHENTICATION_REVOKED)
                        return
                    }
                    coordinator.completeInitialSync()
                    if (result.failure != NotificationCatchUpFailure.TRANSIENT) return
                    delay(ReconnectBackoff.jittered(backoffMillis))
                }
            }
            if (revision != syncRevision) return
            backoffMillis = ReconnectBackoff.next(backoffMillis, 0L)
        }
    }

    private fun suppress(ids: Collection<String>) {
        onCancelled(coordinator.suppress(ids) { requestSync() })
    }

    private fun markReady(ready: CompletableDeferred<Unit>) {
        if (readyAtMillis == null) readyAtMillis = clockMillis()
        ready.complete(Unit)
    }

    private fun handleMessage(webSocket: WebSocket, text: String, ready: CompletableDeferred<Unit>) {
        val payload = try {
            parseJsonObject(text)
        } catch (exception: JSONException) {
            if (!malformedPayloadLogged) {
                Log.w(TAG, "Ignoring malformed WebSocket notification payload")
                malformedPayloadLogged = true
            }
            return
        }
        when (payload.optionalString("type")) {
            "terminal_runtime" -> markReady(ready)
            "ping" -> {
                webSocket.send("""{"type":"pong"}""")
                markReady(ready)
            }
            "NotificationCreatedEvent" -> {
                val record = SoAINotificationParser.parseCreatedEvent(payload) ?: return requestSync()
                coordinator.onCreated(record)
                markReady(ready)
            }
            "NotificationsMarkedReadEvent" -> {
                val ids = SoAINotificationParser.parseMarkedReadIds(payload) ?: return requestSync()
                suppress(ids)
            }
            "NotificationDeletedEvent" -> {
                val id = payload.optionalString("notification_id") ?: return requestSync()
                suppress(listOf(id))
            }
            "NotificationsClearedEvent" -> {
                coordinator.invalidateUnread()
                requestSync()
            }
        }
    }

    private enum class SocketPhase { HANDSHAKE, OPEN, ENDED, RELEASED }

    companion object {
        private const val TAG = "SoAINotificationLink"
    }
}

enum class NotificationConnectionStatus {
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    CATCHING_UP,
    CATCH_UP_FAILED,
    IDENTITY_MISMATCH,
    CERTIFICATE_APPROVAL_REQUIRED,
    SIGN_IN_REQUIRED,
    ACCESS_DENIED
}
