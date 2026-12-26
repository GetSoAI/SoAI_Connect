// Foreground page recovery after connection failures for ui/PageRecovery.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.soai.android.network.RecoverySchedule
import com.soai.android.network.ServerReachability
import com.soai.android.web.WebViewHost
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class PageRecovery(
    private val activity: AppCompatActivity,
    private val reachability: ServerReachability,
    host: WebViewHost,
    private val reload: () -> Unit
) : DefaultLifecycleObserver {
    private val schedule = RecoverySchedule()
    private var awaitingServer = false
    private var recoveryJob: Job? = null

    init {
        host.onFailure = { recoverable, retryAfterMillis ->
            if (recoverable) schedule.retryAfter(retryAfterMillis)
            stopChecking()
            awaitingServer = recoverable
            startChecking()
        }
        host.onLoadRequested = {
            stopChecking()
            awaitingServer = false
        }
        host.onContent = {
            host.onLoadRequested()
            schedule.onRecovered()
        }
        host.onDestroyed = {
            stopChecking()
            activity.lifecycle.removeObserver(this)
        }
        activity.lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        if (!awaitingServer) return
        schedule.onReturnedToForeground()
        startChecking()
    }

    override fun onStop(owner: LifecycleOwner) = stopChecking()

    private fun startChecking() {
        if (!awaitingServer || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        stopChecking()
        recoveryJob = activity.lifecycleScope.launch {
            reachability.awaitReachable(schedule)
            recoveryJob = null
            awaitingServer = false
            reload()
        }
    }

    private fun stopChecking() {
        recoveryJob?.cancel()
        recoveryJob = null
    }
}
