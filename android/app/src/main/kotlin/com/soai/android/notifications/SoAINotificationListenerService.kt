// Notification service and reconnect supervision for notifications/SoAINotificationListenerService.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.soai.android.network.ReconnectBackoff
import com.soai.android.network.RecoverySchedule
import androidx.core.app.ServiceCompat
import com.soai.android.SoAIApplication
import com.soai.android.data.AppPreferences
import com.soai.android.network.HttpClientFactory
import com.soai.android.network.HttpClientRelease
import com.soai.android.network.LocalNetworkAccess
import com.soai.android.network.ServerConnection
import com.soai.android.network.ServerIdentityException
import com.soai.android.network.ServerUnavailableException
import com.soai.android.network.isTlsVerificationFailure
import com.soai.android.network.verify
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SoAINotificationListenerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val networkChanges = Channel<Unit>(Channel.CONFLATED)
    private lateinit var prefs: AppPreferences
    private var listenerJob: Job? = null
    private var latestStartId = 0
    private var statusJob: Job? = null
    private var requestedStatus = NotificationConnectionStatus.CONNECTING
    private var displayedStatus = NotificationConnectionStatus.CONNECTING
    private var activeAuthentication: String? = null
    private var activeConnection: SoAINotificationConnection? = null
    private var activeServer: ServerConnection? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences.getInstance(this)
        SoAINotificationChannels.ensure(this)
        val foregroundServiceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        foregroundStarted = try {
            ServiceCompat.startForeground(
                this,
                FOREGROUND_NOTIFICATION_ID,
                SoAINotificationPresenter.buildForegroundNotification(this, NotificationConnectionStatus.CONNECTING),
                foregroundServiceType
            )
            true
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Android rejected the notification listener foreground start", exception)
            false
        }
        if (foregroundStarted) observeNetworkChanges()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val server = prefs.connection()
        val credentials = server?.let { SoAINotificationServiceController.listenerCredentials(this, prefs, it.url) }
        val authentication = credentials?.authentication
        if (!foregroundStarted || server == null || authentication == null) {
            listenerJob?.cancel()
            statusJob?.cancel()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (activeServer == server && activeAuthentication == authentication && listenerJob?.isActive == true) {
            if (requestedStatus == NotificationConnectionStatus.CATCH_UP_FAILED ||
                requestedStatus == NotificationConnectionStatus.ACCESS_DENIED
            ) activeConnection?.requestSync()
            return START_STICKY
        }
        listenerJob?.cancel()
        statusJob?.cancel()
        activeConnection = null
        activeServer = server
        activeAuthentication = authentication
        showConnectionStatus(NotificationConnectionStatus.CONNECTING)
        val seenStore = SoAINotificationSeenStore(prefs)
        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                var outcome: SessionConnectionOutcome?
                do {
                    outcome = runListener(server, authentication, credentials.header, seenStore)
                    if (isActive && listenerJob === coroutineContext[Job] && outcome == SessionConnectionOutcome.AUTHENTICATION_REVOKED &&
                        server == prefs.connection() && listenerAllowed(server.url, authentication)
                    ) {
                        SoAINotificationPresenter.cancelDisplayed(this@SoAINotificationListenerService)
                        prefs.clearNativeNotificationState()
                    }
                } while (isActive && outcome != SessionConnectionOutcome.AUTHENTICATION_REVOKED &&
                    outcome != SessionConnectionOutcome.FAILED && server == prefs.connection() && canConnect(server.url, authentication))
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Notification listener stopped after an unexpected failure", exception)
            } finally {
                if (isActive && listenerJob === coroutineContext[Job]) stopSelf(latestStartId)
            }
        }
        listenerJob = job
        job.start()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SoAINotificationChannels.ensure(this)
        postConnectionStatus(displayedStatus)
    }

    override fun onDestroy() {
        foregroundStarted = false
        serviceScope.cancel()
        networkCallback?.let { callback ->
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        }
        networkCallback = null
        networkChanges.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun observeNetworkChanges() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networkChanges.trySend(Unit)
            }

            override fun onLost(network: Network) {
                networkChanges.trySend(Unit)
            }
        }
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (exception: RuntimeException) {
            Log.w(TAG, "Network-change observation unavailable; timed reconnection remains active", exception)
        }
    }

    private suspend fun runListener(
        server: ServerConnection,
        authentication: String,
        cookieHeader: String?,
        seenStore: SoAINotificationSeenStore
    ): SessionConnectionOutcome? {
        val serverUrl = server.url
        val owner = currentCoroutineContext()[Job]
        fun current() = owner?.isActive == true && listenerJob === owner && activeServer == server && foregroundStarted &&
            prefs.connection() == server && listenerAllowed(serverUrl, authentication)
        var backoffMillis = ReconnectBackoff.INITIAL_MILLIS
        var lastOutcome: SessionConnectionOutcome? = null
        val webSocketClient = HttpClientFactory.createPinnedWebSocket(server)
        val restClient = HttpClientFactory.createPinnedRest(server)
        val unreadSchedule = RecoverySchedule()
        val apiClient = SoAINotificationApiClient(restClient, server, cookieHeader)
        try {
            while (currentCoroutineContext().isActive && server == prefs.connection() && canConnect(serverUrl, authentication)) {
                while (networkChanges.tryReceive().isSuccess) Unit
                try {
                    server.verify(restClient)
                } catch (failure: IOException) {
                    if (!current()) break
                    showConnectionStatus(
                        when {
                            failure is ServerIdentityException -> NotificationConnectionStatus.IDENTITY_MISMATCH
                            isTlsVerificationFailure(failure) -> NotificationConnectionStatus.CERTIFICATE_APPROVAL_REQUIRED
                            else -> NotificationConnectionStatus.RECONNECTING
                        }
                    )
                    val retryAfter = (failure as? ServerUnavailableException)?.retryAfterMillis
                    ReconnectBackoff.awaitReconnect(backoffMillis, retryAfter, networkChanges)
                    backoffMillis = ReconnectBackoff.next(backoffMillis, 0)
                    continue
                }
                if (!current()) break
                val connection = SoAINotificationConnection(
                    apiClient,
                    seenStore,
                    deliver = { record ->
                        current() && (SoAIApplication.instance.isAppForegrounded() ||
                            SoAINotificationPresenter.show(this, SoAINotificationTextResolver.resolveDisplay(this, record)))
                    },
                    onCancelled = { ids -> if (current()) SoAINotificationPresenter.cancelKnown(this, ids) },
                    onStatus = { status -> if (current()) showConnectionStatus(status) },
                    displayedIds = { SoAINotificationPresenter.displayedIds(this) },
                    unreadSchedule = unreadSchedule,
                    isCurrent = ::current
                )
                activeConnection = connection
                val outcome = try {
                    connection.run(webSocketClient, networkChanges) { current() && canConnect(serverUrl, authentication) }
                } finally {
                    if (activeConnection === connection) activeConnection = null
                }
                lastOutcome = outcome
                if (outcome == SessionConnectionOutcome.AUTHENTICATION_REVOKED || outcome == SessionConnectionOutcome.FAILED) break
                if (!current() || !canConnect(serverUrl, authentication) || !current()) break
                if (outcome == SessionConnectionOutcome.NETWORK_CHANGED) {
                    showConnectionStatus(NotificationConnectionStatus.RECONNECTING)
                    continue
                }
                backoffMillis = ReconnectBackoff.next(backoffMillis, connection.connectionLifetimeMillis)
                ReconnectBackoff.awaitReconnect(backoffMillis, connection.retryAfterMillis, networkChanges)
            }
        } finally {
            HttpClientRelease.release(restClient, webSocketClient)
        }
        return lastOutcome
    }

    private fun showConnectionStatus(status: NotificationConnectionStatus) {
        if (status == requestedStatus && (statusJob?.isActive == true || displayedStatus == status)) return
        requestedStatus = status
        statusJob?.cancel()
        statusJob = serviceScope.launch {
            if (status in BRIEF_STATUSES) delay(BRIEF_STATUS_DELAY_MILLIS)
            val server = activeServer ?: return@launch
            val authentication = activeAuthentication ?: return@launch
            if (status == displayedStatus || prefs.connection() != server || !listenerAllowed(server.url, authentication)) return@launch
            postConnectionStatus(status)
        }
    }

    private fun postConnectionStatus(status: NotificationConnectionStatus) {
        if (!foregroundStarted || !SoAINotificationPresenter.canRunListener(this)) return
        val notification = SoAINotificationPresenter.buildForegroundNotification(this, status)
        if (SoAINotificationPresenter.post(this, null, FOREGROUND_NOTIFICATION_ID, notification)) {
            displayedStatus = status
        }
    }

    private suspend fun canConnect(serverUrl: String, authentication: String): Boolean =
        listenerAllowed(serverUrl, authentication) && withContext(Dispatchers.IO) {
            !LocalNetworkAccess.serverBlocked(this@SoAINotificationListenerService, serverUrl)
        } && listenerAllowed(serverUrl, authentication)

    private fun listenerAllowed(serverUrl: String, authentication: String): Boolean =
        activeAuthentication == authentication &&
            authentication == SoAINotificationServiceController.listenerCredentials(this, prefs, serverUrl)?.authentication

    companion object {
        private const val TAG = "SoAINotificationSvc"
        private const val FOREGROUND_NOTIFICATION_ID = 4601
        private const val BRIEF_STATUS_DELAY_MILLIS = 2_000L
        private val BRIEF_STATUSES = setOf(
            NotificationConnectionStatus.CONNECTING,
            NotificationConnectionStatus.RECONNECTING,
            NotificationConnectionStatus.CATCHING_UP
        )
    }
}
