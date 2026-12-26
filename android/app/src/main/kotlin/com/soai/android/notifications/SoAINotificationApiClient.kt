// Authenticated notification requests and typed catch-up outcomes for notifications/SoAINotificationApiClient.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import com.soai.android.R
import com.soai.android.network.ServerConnection
import com.soai.android.network.SoAIAuthenticatedRequest
import com.soai.android.network.executeHttpCall
import com.soai.android.network.isTlsVerificationFailure
import com.soai.android.network.readBoundedBody
import com.soai.android.network.retryAfterMillis
import com.soai.android.web.WebPageFailure
import java.io.IOException
import okhttp3.HttpUrl
import com.soai.android.network.isTransientHttpStatus
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import com.soai.android.network.parseJsonObject

internal class SoAINotificationApiClient(
    private val httpClient: OkHttpClient,
    val server: ServerConnection,
    private val cookieHeader: String?
) {
    private val notificationsUrl = server.endpoint.newBuilder().addPathSegments("api/v1/webui/notifications").build()

    suspend fun fetchUnread(
        displayed: Set<String> = emptySet(),
        isCurrent: () -> Boolean = { true },
        needsConfirmation: (List<SoAINotificationRecord>) -> Boolean = { false }
    ): UnreadNotificationResult {
        fun superseded() = UnreadNotificationResult.Failed(NotificationCatchUpFailure.SUPERSEDED)
        if (!isCurrent()) return superseded()
        val initial = fetchPage(null)
        if (!isCurrent()) return superseded()
        val first = if (initial is UnreadNotificationResult.Fetched && needsConfirmation(initial.records)) {
            if (!isCurrent()) return superseded()
            val confirmation = fetchPage(null)
            if (!isCurrent()) return superseded()
            if (confirmation is UnreadNotificationResult.Fetched && confirmation.records != initial.records &&
                needsConfirmation(confirmation.records)
            ) {
                return UnreadNotificationResult.Failed(NotificationCatchUpFailure.INVALID_RESPONSE)
            }
            confirmation
        } else initial
        if (first !is UnreadNotificationResult.Fetched || !first.hasMore || displayed.isEmpty()) return first
        val found = first.records.mapTo(mutableSetOf()) { it.id }
        var page: UnreadNotificationResult.Fetched = first
        repeat(MAX_EXTRA_PAGES) {
            if (found.containsAll(displayed)) return first.copy(olderDisplayed = displayed)
            val previous = page.records.last()
            if (!isCurrent()) return superseded()
            val next = fetchPage(previous)
            if (!isCurrent()) return superseded()
            if (next is UnreadNotificationResult.Failed) {
                return when (next.failure) {
                    NotificationCatchUpFailure.TRANSIENT ->
                        next.copy(newest = first.copy(olderDisplayed = displayed.intersect(found)))
                    else -> next
                }
            }
            check(next is UnreadNotificationResult.Fetched)
            if (next.records.any { !found.add(it.id) } ||
                next.unreadCount != first.unreadCount ||
                (next.unreadCount != null && (found.size > next.unreadCount || next.hasMore != (found.size < next.unreadCount)))
            ) {
                return UnreadNotificationResult.Failed(NotificationCatchUpFailure.INVALID_RESPONSE)
            }
            if (!next.hasMore) {
                val complete = first.unreadCount == found.size && next.unreadCount == found.size
                return first.copy(complete = complete, hasMore = false, olderDisplayed = displayed.intersect(found))
            }
            page = next
        }
        return first.copy(olderDisplayed = displayed.intersect(found))
    }

    private suspend fun fetchPage(before: SoAINotificationRecord?): UnreadNotificationResult {
        return try {
            executeHttpCall(httpClient, buildUnreadRequest(before)) { response ->
                if (response.code != 200) {
                    return@executeHttpCall UnreadNotificationResult.Failed(
                        when {
                            response.code == 401 -> NotificationCatchUpFailure.AUTHENTICATION_REQUIRED
                            response.code == 403 -> NotificationCatchUpFailure.ACCESS_DENIED
                            isTransientHttpStatus(response.code) -> NotificationCatchUpFailure.TRANSIENT
                            else -> NotificationCatchUpFailure.INVALID_RESPONSE
                        },
                        retryAfterMillis(response.header("Retry-After"))
                    )
                }
                val body = readBoundedBody(response, MAX_UNREAD_BODY_BYTES)
                    ?: return@executeHttpCall UnreadNotificationResult.Failed(NotificationCatchUpFailure.INVALID_RESPONSE)
                val page = SoAINotificationParser.parseUnread(body, before)
                if (before == null && page.unreadCount != null && page.hasMore != (page.unreadCount > page.records.size)) {
                    UnreadNotificationResult.Failed(NotificationCatchUpFailure.INVALID_RESPONSE)
                } else page
            }
        } catch (exception: IOException) {
            UnreadNotificationResult.Failed(
                if (isTlsVerificationFailure(exception)) NotificationCatchUpFailure.CERTIFICATE_APPROVAL_REQUIRED
                else NotificationCatchUpFailure.TRANSIENT
            )
        } catch (exception: JSONException) {
            UnreadNotificationResult.Failed(NotificationCatchUpFailure.INVALID_RESPONSE)
        }
    }

    suspend fun openNotification(notificationId: String): NotificationOpenResult {
        val invalid = NotificationOpenResult.Failed(R.string.session_action_failed)
        if (notificationId.isBlank() || notificationId == "." || notificationId == "..") return invalid
        val address = notificationsUrl.newBuilder()
            .addPathSegment(notificationId)
            .addPathSegment("open")
            .build()
        val request = authenticatedRequest(address).post("{}".toRequestBody(SoAIAuthenticatedRequest.json)).build()
        return try {
            executeHttpCall(httpClient, request) { response ->
                if (response.code != 200) {
                    return@executeHttpCall NotificationOpenResult.Failed(
                        WebPageFailure.httpMessageResource(response.code),
                        retryAfterMillis(response.header("Retry-After"))
                    )
                }
                val body = readBoundedBody(response, MAX_UNREAD_BODY_BYTES) ?: return@executeHttpCall invalid
                val record = SoAINotificationParser.parseRecord(parseJsonObject(body))
                if (record == null || record.id != notificationId) invalid else NotificationOpenResult.Opened(record)
            }
        } catch (_: JSONException) {
            invalid
        } catch (failure: IOException) {
            NotificationOpenResult.Failed(WebPageFailure.networkMessageResource(failure))
        }
    }

    fun buildWebSocketRequest(): Request {
        val address = server.endpoint.newBuilder().addPathSegments("api/v1/system/ws")
            .addQueryParameter("notification_templates", SoAINotificationTemplates.negotiationValue)
            .build()
        return authenticatedRequest(address).build()
    }

    private fun buildUnreadRequest(before: SoAINotificationRecord?): Request {
        val address = notificationsUrl.newBuilder()
            .addQueryParameter("limit", UNREAD_LIMIT.toString())
            .addQueryParameter("unread_only", "true")
        if (before != null) {
            address.addQueryParameter("before_created_at_ms", before.createdAtMs.toString())
            address.addQueryParameter("before_id", before.id)
        }
        return authenticatedRequest(address.build()).build()
    }

    suspend fun probeAuthentication(): AuthenticationProbe {
        val address = server.endpoint.newBuilder().addPathSegments("api/v1/webui/users/me").build()
        return try {
            executeHttpCall(httpClient, authenticatedRequest(address).build()) { response ->
                SessionClosePolicy.authenticationProbe(response.code, retryAfterMillis(response.header("Retry-After")))
            }
        } catch (failure: IOException) {
            if (isTlsVerificationFailure(failure)) AuthenticationProbe.CertificateRequired
            else AuthenticationProbe.Unavailable(null)
        }
    }

    private fun authenticatedRequest(address: HttpUrl): Request.Builder {
        return SoAIAuthenticatedRequest.applyHeaders(Request.Builder().url(address), server.url, cookieHeader)
            .header("X-SoAI-Notification-Templates", SoAINotificationTemplates.negotiationValue)
    }

    companion object {
        const val UNREAD_LIMIT = 500
        private const val MAX_EXTRA_PAGES = 2
        private const val MAX_UNREAD_BODY_BYTES = 2L * 1024L * 1024L
    }
}

internal sealed interface NotificationOpenResult {
    data class Opened(val record: SoAINotificationRecord) : NotificationOpenResult
    data class Failed(val message: Int, val retryAfterMillis: Long? = null) : NotificationOpenResult
}

sealed interface UnreadNotificationResult {
    data class Fetched(
        val records: List<SoAINotificationRecord>,
        val complete: Boolean = records.size < SoAINotificationApiClient.UNREAD_LIMIT,
        val hasMore: Boolean = false,
        val unreadCount: Int? = null,
        val olderDisplayed: Set<String> = emptySet()
    ) : UnreadNotificationResult {
        fun covers(displayed: Set<String>): Boolean = complete || displayed.all { id ->
            id in olderDisplayed || records.any { it.id == id }
        }
    }

    data class Failed(
        val failure: NotificationCatchUpFailure,
        val retryAfterMillis: Long? = null,
        val newest: Fetched? = null
    ) : UnreadNotificationResult
}

enum class NotificationCatchUpFailure {
    SUPERSEDED,
    TRANSIENT,
    AUTHENTICATION_REQUIRED,
    ACCESS_DENIED,
    CERTIFICATE_APPROVAL_REQUIRED,
    INVALID_RESPONSE
}
