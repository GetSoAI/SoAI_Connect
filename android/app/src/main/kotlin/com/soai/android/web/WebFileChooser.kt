// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.Manifest
import android.content.ClipData
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.soai.android.R
import java.io.File
import java.io.IOException

internal fun isExternalContent(uri: Uri, packageName: String): Boolean =
    uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank() &&
        uri.authority?.substringAfterLast('@') != "$packageName.fileprovider"

class WebFileChooser(
    private val activity: AppCompatActivity,
    private val launchIntent: (Intent) -> Unit,
    private val requestCameraPermission: () -> Unit,
    private val onPickerUnavailable: () -> Unit
) {

    private enum class RequestPhase { IDLE, CAMERA_PERMISSION, PICKER }

    private var requestPhase = RequestPhase.IDLE
    private class Selection(val owner: WebView?, val callback: ValueCallback<Array<Uri>>) {
        var fallback: Intent? = null
    }

    private class Capture(val uri: Uri, val file: File)

    private var pending: Selection? = null
    private var capture: Capture? = null

    internal val pickerPending: Boolean get() = requestPhase == RequestPhase.PICKER

    fun saveState(outState: Bundle) {
        outState.putString(REQUEST_PHASE, requestPhase.name)
        capture?.file?.let { file -> outState.putString(CAPTURE_FILE, file.name) }
    }

    fun restoreState(savedState: Bundle?) {
        requestPhase = RequestPhase.entries.firstOrNull { phase ->
            phase.name == savedState?.getString(REQUEST_PHASE)
        } ?: RequestPhase.IDLE
        val directory = File(activity.cacheDir, CameraCaptureFiles.DIRECTORY)
        val file = CameraCaptureFiles.savedCapture(directory, savedState?.getString(CAPTURE_FILE)) ?: return
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        revokeCameraUriPermission(uri)
        CameraCaptureFiles.remove(file)
    }

    fun show(
        owner: WebView?,
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams
    ) {
        if (requestPhase != RequestPhase.IDLE || pending != null) {
            callback.onReceiveValue(null)
            return
        }
        val selection = Selection(owner, callback)
        pending = selection

        try {
            if (!params.isCaptureEnabled || !acceptsImages(params)) {
                launchPicker(selectionIntent(params))
                return
            }
            selection.fallback = selectionIntent(params)
            if (!hasCameraPermission()) {
                requestPhase = RequestPhase.CAMERA_PERMISSION
                requestCameraPermission()
                return
            }
            launchCaptureOrFallback(selection, true)
        } catch (exception: RuntimeException) {
            pickerFailed(exception)
        }
    }

    fun onCameraPermissionResult(granted: Boolean) {
        if (requestPhase != RequestPhase.CAMERA_PERMISSION) return
        requestPhase = RequestPhase.IDLE
        val selection = pending ?: return

        try {
            launchCaptureOrFallback(selection, granted)
        } catch (exception: RuntimeException) {
            pickerFailed(exception)
        }
    }

    private fun pickerFailed(exception: RuntimeException) {
        requestPhase = RequestPhase.IDLE
        Log.w(TAG, "Unable to launch file chooser", exception)
        abortPending()
        onPickerUnavailable()
    }

    private fun selectionIntent(params: WebChromeClient.FileChooserParams): Intent {
        return params.createIntent().apply {
            if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }
    }

    private fun selectedUris(result: ActivityResult): Array<Uri>? {
        if (result.resultCode != AppCompatActivity.RESULT_OK) return null
        val selection = result.data?.clipData
        val selected = if (selection == null || selection.itemCount == 0) {
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data) ?: return null
        } else {
            Array(selection.itemCount) { index -> selection.getItemAt(index).uri ?: return null }
        }
        return selected.takeIf { uris ->
            uris.isNotEmpty() && uris.all { uri ->
                uri == capture?.uri || isExternalContent(uri, activity.packageName)
            }
        }
    }

    private fun launchCaptureOrFallback(selection: Selection, captureAllowed: Boolean) {
        if (captureAllowed) {
            try {
                val captureIntent = tryCreateCameraCaptureIntent()
                if (captureIntent != null) {
                    launchPicker(captureIntent)
                    selection.fallback = null
                    return
                }
            } catch (exception: RuntimeException) {
                Log.w(TAG, "Camera capture unavailable; opening file selection", exception)
                releaseCapture()
            }
        }
        val fallbackIntent = selection.fallback
        selection.fallback = null
        if (fallbackIntent == null) {
            abortPending()
            onPickerUnavailable()
            return
        }
        launchPicker(fallbackIntent)
    }

    private fun launchPicker(intent: Intent) {
        requestPhase = RequestPhase.PICKER
        try {
            launchIntent(intent)
        } catch (exception: RuntimeException) {
            requestPhase = RequestPhase.IDLE
            throw exception
        }
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun handleResult(result: ActivityResult) {
        if (requestPhase != RequestPhase.PICKER) return
        requestPhase = RequestPhase.IDLE
        val callback = pending?.callback ?: return
        pending = null

        val selected = selectedUris(result)
        val captured = capture?.uri
        val file = capture?.file
        val useCapture = captured != null && result.resultCode == AppCompatActivity.RESULT_OK &&
            (selected == null || captured in selected)
        val validCapture = useCapture && file?.isFile == true && file.length() > 0L
        releaseCapture(keepFile = validCapture)
        callback.onReceiveValue(when {
            !useCapture -> selected
            !validCapture -> null
            selected != null -> selected
            else -> arrayOf(captured)
        })
    }

    private fun releaseCapture(keepFile: Boolean = false) {
        val active = capture ?: return
        revokeCameraUriPermission(active.uri)
        if (!keepFile) CameraCaptureFiles.remove(active.file)
        capture = null
    }

    fun cancelFor(owner: WebView) {
        if (pending?.owner != owner) return
        abortPending()
    }

    fun cancelAll() {
        abortPending()
    }

    private fun abortPending() {
        releaseCapture()
        val callback = pending?.callback
        pending = null
        callback?.onReceiveValue(null)
    }

    private fun tryCreateCameraCaptureIntent(): Intent? {
        val captureDirectory = File(activity.cacheDir, CameraCaptureFiles.DIRECTORY)
        if (!captureDirectory.exists() && !captureDirectory.mkdirs()) {
            Log.w(TAG, "Unable to create capture cache directory")
            return null
        }
        CameraCaptureFiles.pruneStale(captureDirectory, System.currentTimeMillis())
        val photoFile = try {
            CameraCaptureFiles.create(captureDirectory)
        } catch (exception: IOException) {
            Log.w(TAG, "Unable to create capture file", exception)
            return null
        }

        val uri = try {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", photoFile)
        } catch (exception: IllegalArgumentException) {
            Log.w(TAG, "Unable to create capture content URI", exception)
            CameraCaptureFiles.remove(photoFile)
            return null
        }

        capture = Capture(uri, photoFile)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            clipData = ClipData.newUri(activity.contentResolver, activity.getString(R.string.app_name), uri)
        }

        val resolved = activity.packageManager.queryIntentActivities(
            intent,
            PackageManager.MATCH_DEFAULT_ONLY
        )
        if (resolved.isEmpty()) {
            releaseCapture()
            return null
        }

        for (resolveInfo in resolved) {
            activity.grantUriPermission(
                resolveInfo.activityInfo.packageName,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }

        return intent
    }

    private fun revokeCameraUriPermission(uri: Uri) {
        activity.revokeUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }

    private fun acceptsImages(params: WebChromeClient.FileChooserParams): Boolean {
        val types = params.acceptTypes
            ?.map { acceptType -> acceptType.trim().lowercase() }
            ?.filter { acceptType -> acceptType.isNotBlank() }
            ?: emptyList()

        if (types.isEmpty()) return true
        return types.any { acceptType -> acceptType == "image/*" || acceptType.startsWith("image/") }
    }

    private companion object {
        const val REQUEST_PHASE = "web_chooser_request_phase"
        const val CAPTURE_FILE = "web_chooser_capture_file"
        const val TAG = "WebFileChooser"
    }
}
