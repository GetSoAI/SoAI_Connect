// SPDX-License-Identifier: MIT

package com.soai.android.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.os.Build
import androidx.core.content.edit
import com.soai.android.R
import com.soai.android.network.SavedCertificate
import com.soai.android.network.SessionCertificateTrust
import com.soai.android.network.ServerOrigin
import com.soai.android.network.ServerConnection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.soai.android.notifications.SoAINotificationSeenStorage
import org.json.JSONArray
import com.soai.android.notifications.decodeNotificationIds
import java.util.UUID
import com.soai.android.web.AndroidDeviceIdentity

class AppPreferences private constructor(context: Context) : SoAINotificationSeenStorage {

    private val appContext: Context = context.applicationContext

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String?
        get() = prefs.getString(KEY_SERVER_URL, null)
        set(value) = prefs.edit { putString(KEY_SERVER_URL, value) }

    var incognitoMode: Boolean
        get() = prefs.getBoolean(KEY_INCOGNITO_MODE, false)
        set(value) = prefs.edit { putBoolean(KEY_INCOGNITO_MODE, value) }

    var serverInstanceId: String?
        get() = prefs.getString(KEY_SERVER_INSTANCE_ID, null)
        set(value) = prefs.edit { putString(KEY_SERVER_INSTANCE_ID, value) }

    val wolMac: String?
        get() = prefs.getString(KEY_WOL_MAC, null)

    val wolBroadcastAddress: String?
        get() = prefs.getString(KEY_WOL_BROADCAST_ADDRESS, null)

    val wolPort: Int
        get() = prefs.getInt(KEY_WOL_PORT, DEFAULT_WOL_PORT)

    fun saveWakeOnLan(mac: String?, broadcast: String?, port: Int) {
        prefs.edit {
            putString(KEY_WOL_MAC, mac)
            putString(KEY_WOL_BROADCAST_ADDRESS, broadcast)
            putInt(KEY_WOL_PORT, port)
        }
    }

    var androidNotificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_ANDROID_NOTIFICATIONS_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_ANDROID_NOTIFICATIONS_ENABLED, value) }

    var webCachePopulated: Boolean
        get() = prefs.getBoolean(KEY_WEB_CACHE_POPULATED, false)
        set(value) = prefs.edit { putBoolean(KEY_WEB_CACHE_POPULATED, value) }

    val unfinishedDownloadUri: String?
        get() = prefs.getString(KEY_UNFINISHED_DOWNLOAD_URI, null)

    fun recordUnfinishedDownload(uri: String?): Boolean {
        val previous = unfinishedDownloadUri
        val transaction = prefs.edit()
        transaction.putString(KEY_UNFINISHED_DOWNLOAD_URI, uri)
        if (transaction.commit()) return true
        transaction.putString(KEY_UNFINISHED_DOWNLOAD_URI, previous)
        if (!transaction.commit()) Log.e(TAG, "Unfinished download state could not be restored on disk")
        return false
    }

    @get:Synchronized
    val deviceId: String
        get() {
            val stored = prefs.getString(KEY_DEVICE_ID, null)
            if (stored != null) {
                val valid = try {
                    UUID.fromString(stored).toString() == stored.lowercase()
                } catch (exception: IllegalArgumentException) {
                    false
                }
                if (valid) return stored.lowercase()
            }
            val generated = UUID.randomUUID().toString()
            prefs.edit { putString(KEY_DEVICE_ID, generated) }
            return generated
        }

    var deviceLabel: String
        get() {
            val stored = prefs.getString(KEY_DEVICE_LABEL, null)
            if (!stored.isNullOrBlank()) {
                val normalized = AndroidDeviceIdentity.normalizeLabel(stored)
                if (normalized.isNotEmpty()) {
                    if (normalized != stored) prefs.edit { putString(KEY_DEVICE_LABEL, normalized) }
                    return normalized
                }
            }
            val generated = AndroidDeviceIdentity.normalizeLabel(Build.MODEL)
                .ifEmpty {
                    AndroidDeviceIdentity.normalizeLabel(
                        appContext.getString(R.string.default_device_label)
                    )
                }
            prefs.edit { putString(KEY_DEVICE_LABEL, generated) }
            return generated
        }
        set(value) {
            val normalized = AndroidDeviceIdentity.normalizeLabel(value)
            require(normalized.isNotEmpty())
            prefs.edit { putString(KEY_DEVICE_LABEL, normalized) }
        }

    fun deviceIdentity(): AndroidDeviceIdentity {
        return AndroidDeviceIdentity(deviceId, deviceLabel)
    }

    override val notificationBaselineServerUrl: String?
        get() = prefs.all[KEY_NOTIFICATION_BASELINE_SERVER_URL] as? String

    override val notificationSeenIds: List<String>?
        get() {
            val values = prefs.all
            val baseline = values[KEY_NOTIFICATION_BASELINE_SERVER_URL]
            if (baseline != null && (baseline !is String || ServerOrigin.normalize(baseline) == null)) return null
            return decodeNotificationIds(values[KEY_NOTIFICATION_SEEN_IDS])
        }

    override fun saveNotificationHistory(ids: List<String>, baselineServer: String?) {
        prefs.edit {
            putString(KEY_NOTIFICATION_SEEN_IDS, JSONArray(ids).toString())
            if (baselineServer != null) putString(KEY_NOTIFICATION_BASELINE_SERVER_URL, baselineServer)
        }
    }

    private fun SharedPreferences.Editor.removeCertificate() {
        remove(KEY_TRUSTED_SERVER_ORIGIN)
        remove(KEY_TRUSTED_SERVER_INSTANCE_ID)
        remove(KEY_TRUSTED_SERVER_CERT_SHA256)
    }

    fun clearTrustedServerCertificate() {
        SessionCertificateTrust.clear()
        prefs.edit { removeCertificate() }
    }

    fun saveConnectedServer(serverUrl: String, instanceId: String) {
        val origin = requireNotNull(ServerOrigin.normalize(serverUrl))
        require(instanceId.isNotBlank())
        val certificate = savedCertificate(origin, instanceId)
        if (SessionCertificateTrust.fingerprintFor(origin, instanceId) == null) SessionCertificateTrust.clear()
        prefs.edit {
            if (certificate == SavedCertificate.Absent) removeCertificate()
            putString(KEY_SERVER_URL, serverUrl)
            putString(KEY_SERVER_INSTANCE_ID, instanceId)
        }
    }

    fun hasConnectedServer(): Boolean = connection() != null || (serverUrl != null && hasInvalidSavedPin())

    fun hasInvalidSavedPin(): Boolean = savedCertificate() == SavedCertificate.Invalid

    internal fun savedCertificate(
        origin: String? = serverUrl?.let(ServerOrigin::normalize),
        instanceId: String? = serverInstanceId
    ): SavedCertificate {
        val values = prefs.all
        return SavedCertificate.classify(
            origin, instanceId, values[KEY_TRUSTED_SERVER_ORIGIN],
            values[KEY_TRUSTED_SERVER_INSTANCE_ID], values[KEY_TRUSTED_SERVER_CERT_SHA256]
        )
    }

    internal fun connection(): ServerConnection? {
        val url = serverUrl ?: return null
        val endpoint = url.toHttpUrlOrNull() ?: return null
        if (endpoint.username.isNotEmpty() || endpoint.password.isNotEmpty() || endpoint.encodedPath != "/" ||
            endpoint.query != null || endpoint.fragment != null
        ) return null
        val origin = ServerOrigin.normalize(url) ?: return null
        val instance = serverInstanceId?.takeIf { it.isNotBlank() } ?: return null
        val certificate = SessionCertificateTrust.resolve(origin, instance, savedCertificate(origin, instance))
        if (certificate == SavedCertificate.Invalid) return null
        val fingerprint = (certificate as? SavedCertificate.Binding)?.fingerprint
        return ServerConnection(url, instance, fingerprint)
    }

    fun saveTrustedServerCertificate(origin: String, instanceId: String, fingerprint: String) {
        prefs.edit {
            putString(KEY_TRUSTED_SERVER_ORIGIN, origin)
            putString(KEY_TRUSTED_SERVER_INSTANCE_ID, instanceId)
            putString(KEY_TRUSTED_SERVER_CERT_SHA256, fingerprint)
        }
    }

    private fun SharedPreferences.Editor.removeNotificationHistory() {
        remove(KEY_NOTIFICATION_BASELINE_SERVER_URL)
        remove(KEY_NOTIFICATION_SEEN_IDS)
    }

    fun clearNativeNotificationState() {
        prefs.edit { removeNotificationHistory() }
    }

    fun clearServerState() {
        SessionCertificateTrust.clear()
        prefs.edit {
            remove(KEY_SERVER_URL)
            remove(KEY_SERVER_INSTANCE_ID)
            removeCertificate()
            removeNotificationHistory()
            putBoolean(KEY_WEB_CACHE_POPULATED, false)
        }
    }

    companion object {
        private const val PREFS_NAME = "soai_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_INCOGNITO_MODE = "incognito_mode"
        private const val KEY_SERVER_INSTANCE_ID = "server_instance_id"
        private const val KEY_TRUSTED_SERVER_ORIGIN = "trusted_server_origin"
        private const val KEY_TRUSTED_SERVER_INSTANCE_ID = "trusted_server_instance_id"
        private const val KEY_TRUSTED_SERVER_CERT_SHA256 = "trusted_server_cert_sha256"
        private const val KEY_WOL_MAC = "wol_mac"
        private const val KEY_WOL_BROADCAST_ADDRESS = "wol_broadcast_address"
        private const val KEY_WOL_PORT = "wol_port"
        private const val KEY_ANDROID_NOTIFICATIONS_ENABLED = "android_notifications_enabled"
        private const val KEY_WEB_CACHE_POPULATED = "web_cache_populated"
        private const val KEY_UNFINISHED_DOWNLOAD_URI = "unfinished_download_uri"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_LABEL = "device_label"
        private const val KEY_NOTIFICATION_BASELINE_SERVER_URL = "notification_baseline_server_url"
        private const val KEY_NOTIFICATION_SEEN_IDS = "notification_seen_ids"
        private const val DEFAULT_WOL_PORT = 9

        private const val TAG = "AppPreferences"

        @Volatile
        private var instance: AppPreferences? = null

        fun getInstance(context: Context): AppPreferences {
            return instance ?: synchronized(this) {
                instance ?: AppPreferences(context.applicationContext).also { instance = it }
            }
        }
    }
}
