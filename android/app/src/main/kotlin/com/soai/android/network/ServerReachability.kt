// SoAI availability checks during foreground recovery for network/ServerReachability.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import com.soai.android.data.AppPreferences
import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

internal class ServerReachability(private val context: Context, private val prefs: AppPreferences) {

    suspend fun awaitReachable(schedule: RecoverySchedule) {
        val connection = prefs.connection() ?: return
        val client = HttpClientFactory.createPinnedRest(connection)
        val networkChanges = Channel<Unit>(Channel.CONFLATED)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val initialNetwork = connectivity.activeNetwork
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (network != initialNetwork) networkChanges.trySend(Unit)
            }

            override fun onLost(network: Network) {
                if (network == initialNetwork) networkChanges.trySend(Unit)
            }
        }
        val observing = try {
            connectivity.registerDefaultNetworkCallback(callback)
            true
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Network-change observation unavailable; timed recovery remains active", exception)
            false
        }
        try {
            do {
                val delayMillis = schedule.nextDelayMillis()
                if (delayMillis > 0) withTimeoutOrNull(ReconnectBackoff.jittered(delayMillis)) { networkChanges.receive() }
                delay(maxOf(NETWORK_SETTLE_MILLIS, schedule.remainingWaitMillis()))
            } while (!check(client, connection, schedule))
        } finally {
            HttpClientRelease.release(client)
            networkChanges.cancel()
            if (observing) connectivity.unregisterNetworkCallback(callback)
        }
    }

    private suspend fun check(client: OkHttpClient, connection: ServerConnection, schedule: RecoverySchedule): Boolean {
        if (connection != prefs.connection()) return true
        return try {
            connection.verify(client)
            true
        } catch (failure: IOException) {
            if (failure is ServerUnavailableException) schedule.retryAfter(failure.retryAfterMillis)
            failure is ServerIdentityException || isTlsVerificationFailure(failure)
        }
    }

    private companion object {
        const val TAG = "ServerReachability"
        const val NETWORK_SETTLE_MILLIS = 250L
    }
}

internal class RecoverySchedule(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var retryAt = 0L

    fun retryAfter(millis: Long?) {
        if (millis == null || millis <= 0L) return
        val current = now()
        retryAt = maxOf(retryAt, current + millis.coerceAtMost(Long.MAX_VALUE - current))
    }

    fun remainingWaitMillis(): Long = (retryAt - now()).coerceAtLeast(0L)

    private var failures = 0
    private var checkImmediately = false

    fun nextDelayMillis(): Long {
        if (checkImmediately) {
            checkImmediately = false
            return 0L
        }
        val delayMillis = DELAYS_MILLIS[failures.coerceAtMost(DELAYS_MILLIS.lastIndex)]
        failures += 1
        return delayMillis
    }

    fun onReturnedToForeground() {
        checkImmediately = true
        failures = 0
    }

    fun onRecovered() {
        retryAt = 0L
        failures = 0
        checkImmediately = false
    }

    private companion object {
        val DELAYS_MILLIS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
    }
}
