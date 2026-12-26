// SPDX-License-Identifier: MIT

package com.soai.android.network

import kotlin.random.Random
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal object ReconnectBackoff {
    const val INITIAL_MILLIS = 1_000L
    const val MAX_MILLIS = 60_000L
    const val STABLE_CONNECTION_MILLIS = 30_000L

    fun next(currentMillis: Long, connectionLifetimeMillis: Long): Long {
        if (connectionLifetimeMillis >= STABLE_CONNECTION_MILLIS) return INITIAL_MILLIS
        return (currentMillis * 2).coerceAtMost(MAX_MILLIS)
    }

    suspend fun awaitReconnect(ceilingMillis: Long, retryAfterMillis: Long?, networkChanges: ReceiveChannel<Unit>) {
        val wait = jittered(ceilingMillis)
        if (retryAfterMillis != null && retryAfterMillis > 0) delay(maxOf(retryAfterMillis, wait))
        else withTimeoutOrNull(wait) { networkChanges.receive() }
    }

    fun jittered(ceilingMillis: Long, random: Random = Random.Default): Long {
        val ceiling = ceilingMillis.coerceIn(INITIAL_MILLIS, MAX_MILLIS)
        val half = ceiling / 2
        return half + random.nextLong(half + 1)
    }
}
