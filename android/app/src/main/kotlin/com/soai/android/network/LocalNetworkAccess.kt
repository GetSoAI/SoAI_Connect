// Android local network permission and destination policy for network/LocalNetworkAccess.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object LocalNetworkAccess {
    fun permissionGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    fun serverBlocked(context: Context, serverUrl: String): Boolean =
        !permissionGranted(context) && serverUrl.toHttpUrlOrNull()?.host?.let(::isLocalDestination) == true

    fun isLocalDestination(
        hostname: String,
        resolve: (String) -> List<InetAddress>
    ): Boolean {
        val normalized = hostname.trimEnd('.')
        if (normalized.endsWith(".local", ignoreCase = true)) return true
        return allResolvedAddressesMatch(normalized, resolve) { address ->
            !address.isLoopbackAddress && !address.isAnyLocalAddress &&
                (address.isSiteLocalAddress || address.isLinkLocalAddress || address.isUniqueLocal())
        }
    }

    fun isLocalDestination(hostname: String): Boolean =
        isLocalDestination(hostname) { host -> InetAddress.getAllByName(host).toList() }
}

internal fun InetAddress.isUniqueLocal(): Boolean =
    address.size == 16 && (address[0].toInt() and 0xfe) == 0xfc

internal fun allResolvedAddressesMatch(
    hostname: String,
    resolve: (String) -> List<InetAddress>,
    matches: (InetAddress) -> Boolean
): Boolean {
    val addresses = try {
        resolve(hostname)
    } catch (_: UnknownHostException) {
        return false
    } catch (_: SecurityException) {
        return false
    }
    return addresses.isNotEmpty() && addresses.all(matches)
}
