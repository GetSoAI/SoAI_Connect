// Activity-scoped access to Android's LAN permission for ui/LocalNetworkPermission.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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

    fun showDenied(view: View) = showSettingsAction(view, R.string.local_network_access_required)

    fun offerSettings(view: View) = showSettingsAction(view, R.string.local_network_access_optional)

    private fun showSettingsAction(view: View, message: Int) {
        Snackbar.make(view, message, Snackbar.LENGTH_LONG)
            .setAction(R.string.settings_title) {
                AppNavigation.openAppDetails(activity) { error ->
                    Snackbar.make(view, error, Snackbar.LENGTH_LONG).show()
                }
            }
            .show()
    }
}
