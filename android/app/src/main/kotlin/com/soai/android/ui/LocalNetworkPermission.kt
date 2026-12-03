// Activity-scoped access to Android's LAN permission for ui/LocalNetworkPermission.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.google.android.material.snackbar.Snackbar
import com.soai.android.R
import com.soai.android.network.LocalNetworkAccess
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal class LocalNetworkPermission(private val activity: AppCompatActivity) {
    private var inFlight = false
    private var result: CancellableContinuation<Boolean>? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        inFlight = false
        val continuation = result
        result = null
        if (continuation?.isActive == true) continuation.resume(granted)
    }

    fun saveState(state: Bundle) {
        state.putBoolean("local_network_permission_in_flight", inFlight)
    }

    fun restoreState(state: Bundle?) {
        inFlight = state?.getBoolean("local_network_permission_in_flight") == true
    }

    suspend fun request(): Boolean {
        if (Build.VERSION.SDK_INT < 37 || LocalNetworkAccess.permissionGranted(activity)) return true
        if (inFlight) return false
        return suspendCancellableCoroutine { continuation ->
            result = continuation
            inFlight = true
            try {
                launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            } catch (_: IllegalStateException) {
                inFlight = false
                result = null
                continuation.resume(false)
            }
        }
    }

    fun showDenied(view: View) {
        Snackbar.make(view, R.string.local_network_access_required, Snackbar.LENGTH_LONG)
            .setAction(R.string.settings_title) { openSettings(view) }
            .show()
    }

    fun offerSettings(view: View) {
        Snackbar.make(view, R.string.local_network_access_optional, Snackbar.LENGTH_LONG)
            .setAction(R.string.settings_title) { openSettings(view) }
            .show()
    }

    fun openSettings(view: View) {
        try {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri())
            )
        } catch (_: ActivityNotFoundException) {
            Snackbar.make(view, R.string.error_opening_link, Snackbar.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Snackbar.make(view, R.string.permission_denied, Snackbar.LENGTH_LONG).show()
        }
    }
}
