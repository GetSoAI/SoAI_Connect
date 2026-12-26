// Uploads, capture, downloads and fullscreen for WebUI pages in ui/MainPageCapabilities.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.soai.android.R
import com.soai.android.SoAIApplication
import com.soai.android.SoAIApplication.ExternalScreen
import com.soai.android.data.AppPreferences
import com.soai.android.web.PopupWebViewController
import com.soai.android.web.SoAIWebChromeClientFactory
import com.soai.android.web.WebDownloadController
import com.soai.android.web.WebFileChooser
import com.soai.android.web.WebFullscreenController
import com.soai.android.web.WebHostWindow
import com.soai.android.web.WebPermissionMediator
import com.soai.android.web.WebViewHost

internal class MainPageCapabilities(
    private val activity: AppCompatActivity,
    private val prefs: () -> AppPreferences,
    private val showMessage: (String) -> Unit
) {
    private val fileChooserLauncher: ActivityResultLauncher<Intent> = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        SoAIApplication.instance.onExternalScreenClosed(activity, ExternalScreen.UPLOAD)
        fileChooser.handleResult(result)
    }

    private val downloadLauncher: ActivityResultLauncher<Intent> = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        SoAIApplication.instance.onExternalScreenClosed(activity, ExternalScreen.DOWNLOAD)
        downloads.handleResult(result)
    }

    private val capturePermissionLauncher: ActivityResultLauncher<Array<String>> = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants -> permissions.onRuntimePermissionsResult(grants) }

    private val cameraPermissionLauncher: ActivityResultLauncher<String> = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> fileChooser.onCameraPermissionResult(granted) }

    private val fileChooser = WebFileChooser(
        activity = activity,
        launchIntent = { intent -> launchExternalScreen(fileChooserLauncher, intent, ExternalScreen.UPLOAD) },
        requestCameraPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
        onPickerUnavailable = { showMessage(activity.getString(R.string.error_opening_file_picker)) }
    )

    private val permissions = WebPermissionMediator(
        launchRuntimePermissions = { requested -> capturePermissionLauncher.launch(requested) },
        serverUri = { prefs().serverUrl?.toUri() },
        runtimePermissionGranted = { permission ->
            ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
        }
    )

    private val downloads = WebDownloadController(
        activity = activity,
        prefs = prefs,
        launchSaveScreen = { intent -> launchExternalScreen(downloadLauncher, intent, ExternalScreen.DOWNLOAD) },
        showMessage = showMessage
    )

    private val fullscreen = WebFullscreenController()

    val captureRequestPending: Boolean
        get() = permissions.hasPendingRequest()

    fun saveState(outState: Bundle) {
        outState.putBoolean(DOWNLOAD_PICKER, downloads.pickerPending)
        fileChooser.saveState(outState)
        outState.putBoolean(CAPTURE_PERMISSION_IN_FLIGHT, permissions.hasAndroidRequestInFlight())
    }

    fun restoreState(savedState: Bundle?) {
        downloads.pickerPending = savedState?.getBoolean(DOWNLOAD_PICKER) == true
        fileChooser.restoreState(savedState)
        if (fileChooser.pickerPending) SoAIApplication.instance.onExternalScreenOpened(activity, ExternalScreen.UPLOAD)
        if (downloads.pickerPending) SoAIApplication.instance.onExternalScreenOpened(activity, ExternalScreen.DOWNLOAD)
        permissions.restoreAndroidRequestInFlight(savedState?.getBoolean(CAPTURE_PERMISSION_IN_FLIGHT) == true)
    }

    fun discardUnfinishedDownload() {
        downloads.discardUnfinished()
    }

    fun attach(host: WebViewHost, hostWindow: WebHostWindow, popups: PopupWebViewController, onTitleChanged: (String) -> Unit) {
        host.webView.webChromeClient = SoAIWebChromeClientFactory.create(
            host, popups, fileChooser, permissions, fullscreen, hostWindow, onTitleChanged
        )
        downloads.attach(host)
    }

    fun release(webView: WebView) {
        fullscreen.exit(webView)
        downloads.cancelFor(webView)
        fileChooser.cancelFor(webView)
        permissions.cancelFor(webView)
    }

    private fun launchExternalScreen(launcher: ActivityResultLauncher<Intent>, intent: Intent, screen: ExternalScreen) {
        check(!SoAIApplication.instance.hasExternalScreen())
        launcher.launch(intent)
        SoAIApplication.instance.onExternalScreenOpened(activity, screen)
    }

    private companion object {
        const val DOWNLOAD_PICKER = "download_picker_pending"
        const val CAPTURE_PERMISSION_IN_FLIGHT = "capture_permission_in_flight"
    }
}
