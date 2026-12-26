// Notification session close and authentication outcomes for notifications/SessionClosePolicy.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

object SessionClosePolicy {
    private const val NO_STATUS_RECEIVED = 1005
    private const val NORMAL_CLOSURE = 1000

    fun replyCode(code: Int): Int = if (code == NO_STATUS_RECEIVED) NORMAL_CLOSURE else code

    fun indicatesAuthenticationLoss(code: Int): Boolean = code == 4001

    internal fun authenticationProbe(status: Int, retryAfterMillis: Long?): AuthenticationProbe =
        when (status) {
            200 -> AuthenticationProbe.Authenticated
            401 -> AuthenticationProbe.Rejected
            403 -> AuthenticationProbe.AccessDenied
            else -> AuthenticationProbe.Unavailable(retryAfterMillis)
        }

    internal fun outcomeAfterAuthenticationProbe(probe: AuthenticationProbe): SessionConnectionOutcome =
        if (probe == AuthenticationProbe.Rejected) SessionConnectionOutcome.AUTHENTICATION_REVOKED
        else SessionConnectionOutcome.RECONNECT
}

internal sealed interface AuthenticationProbe {
    data object Authenticated : AuthenticationProbe
    data object Rejected : AuthenticationProbe
    data object AccessDenied : AuthenticationProbe
    data object CertificateRequired : AuthenticationProbe
    data class Unavailable(val retryAfterMillis: Long?) : AuthenticationProbe
}

enum class SessionConnectionOutcome {
    RECONNECT,
    NETWORK_CHANGED,
    AUTHENTICATION_REVOKED,
    FAILED
}
