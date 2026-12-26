// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.Manifest
import android.net.Uri
import android.util.Log
import android.webkit.PermissionRequest
import com.soai.android.network.ServerOrigin

class WebPermissionMediator(
    private val launchRuntimePermissions: (Array<String>) -> Unit,
    private val serverUri: () -> Uri?,
    private val runtimePermissionGranted: (String) -> Boolean,
    private val isTrustedOrigin: (PermissionRequest) -> Boolean = { request ->
        val server = serverUri()
        val origin = request.origin
        server != null && origin != null && ServerOrigin.isSameOrigin(origin, server)
    },
    private val writeWarning: (String) -> Unit = { message -> Log.w(TAG, message) },
    private val writeDebug: (String) -> Unit = { message -> Log.d(TAG, message) }
) {

    private var runtimeRequestInFlight = false
    private class PendingCapture(val owner: Any?, val request: PermissionRequest, val permissions: Set<String>)

    private var pending: PendingCapture? = null

    fun hasAndroidRequestInFlight(): Boolean = runtimeRequestInFlight

    fun restoreAndroidRequestInFlight(inFlight: Boolean) {
        runtimeRequestInFlight = inFlight
    }

    fun hasPendingRequest(): Boolean {
        return pending != null
    }

    fun handleRequest(request: PermissionRequest, owner: Any? = null) {
        if (!isTrustedOrigin(request)) {
            writeWarning("Rejected WebView permission request for an untrusted origin")
            request.deny()
            return
        }

        val runtimePermissions = request.resources.mapNotNull(CAPTURE_PERMISSIONS::get).toSet()

        if (runtimePermissions.isEmpty()) {
            writeWarning("Rejected WebView permission request with no supported capture resource")
            request.deny()
            return
        }

        if (runtimeRequestInFlight) {
            writeWarning("Rejected overlapping WebView permission request")
            request.deny()
            return
        }

        val allGranted = runtimePermissions.all(runtimePermissionGranted)

        if (allGranted) {
            writeDebug("Granted WebView capture request from existing runtime permissions")
            grantCaptureResources(request)
            return
        }

        pending = PendingCapture(owner, request, runtimePermissions)
        writeDebug("Waiting for Android runtime permission result for WebView capture request")
        runtimeRequestInFlight = true
        try {
            launchRuntimePermissions(runtimePermissions.toTypedArray())
        } catch (_: IllegalStateException) {
            runtimeRequestInFlight = false
            cancelPending()
            writeWarning("Unable to request Android capture permission")
        }
    }

    fun handleCanceled(request: PermissionRequest?) {
        if (pending?.request == request) {
            writeDebug("WebView canceled its pending capture permission request")
            pending = null
        }
    }

    fun onRuntimePermissionsResult(grants: Map<String, Boolean>) {
        if (!runtimeRequestInFlight) return
        runtimeRequestInFlight = false
        val capture = pending ?: run {
            writeDebug("Ignoring runtime permission result without a pending WebView request")
            return
        }
        pending = null
        val request = capture.request
        val expectedPermissions = capture.permissions

        val allGranted = expectedPermissions.isNotEmpty() && expectedPermissions.all { permission ->
            grants[permission] == true || runtimePermissionGranted(permission)
        }
        if (!allGranted || !isTrustedOrigin(request)) {
            writeDebug("Android runtime permission denied for WebView capture request")
            request.deny()
            return
        }

        writeDebug("Android runtime permission granted; granting WebView capture request")
        grantCaptureResources(request)
    }

    fun cancelPending() {
        if (pending != null) {
            writeDebug("Canceling pending WebView capture permission request")
        }
        val request = pending?.request
        pending = null
        request?.deny()
    }

    fun cancelFor(owner: Any) {
        if (pending?.owner === owner) cancelPending()
    }

    private fun grantCaptureResources(request: PermissionRequest) {
        val allowedResources = request.resources.filter(CAPTURE_PERMISSIONS::containsKey).toTypedArray()

        if (allowedResources.isEmpty()) {
            request.deny()
            return
        }

        request.grant(allowedResources)
    }

    private companion object {
        val CAPTURE_PERMISSIONS = mapOf(
            PermissionRequest.RESOURCE_AUDIO_CAPTURE to Manifest.permission.RECORD_AUDIO,
            PermissionRequest.RESOURCE_VIDEO_CAPTURE to Manifest.permission.CAMERA
        )
        const val TAG = "WebPermissionMediator"
    }
}
