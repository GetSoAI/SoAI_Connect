// Download destinations, safe names and unfinished-file removal for web/WebDownloadFile.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.MimeTypeMap
import com.soai.android.data.AppPreferences
import java.io.IOException
import java.io.FileNotFoundException
import java.io.OutputStream

internal class WebDownloadFile(private val context: Context, private val prefs: AppPreferences) {
    private val resolver = context.contentResolver

    fun validDestination(uri: Uri): Boolean = try {
        isExternalContent(uri, context.packageName) && DocumentsContract.isDocumentUri(context, uri)
    } catch (failure: RuntimeException) {
        Log.w(TAG, "Cannot validate the selected download destination", failure)
        false
    }

    fun reserve(uri: Uri) {
        if (prefs.unfinishedDownloadUri != null || !prefs.recordUnfinishedDownload(uri.toString())) {
            throw IOException("Cannot record the download destination")
        }
        try {
            resolver.takePersistableUriPermission(uri, WRITE_PERMISSION)
        } catch (_: SecurityException) {
            Log.i(TAG, "Download destination grants temporary access only")
        }
    }

    fun open(uri: Uri): OutputStream =
        resolver.openOutputStream(uri, "wt") ?: throw IOException("Download destination is unavailable")

    fun isPending(uri: Uri): Boolean = prefs.unfinishedDownloadUri == uri.toString()

    fun complete(uri: Uri): Boolean =
        isPending(uri) && releasePermission(uri) && prefs.recordUnfinishedDownload(null)

    fun removePartial(uri: Uri): Boolean = isPending(uri) && deleteDocument(uri)

    private fun deleteDocument(uri: Uri): Boolean =
        try {
            validDestination(uri) && DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: FileNotFoundException) {
            true
        } catch (failure: Exception) {
            Log.w(TAG, "Unable to remove an unfinished download", failure)
            false
        }

    private fun releasePermission(uri: Uri): Boolean {
        return try {
            if (resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }) {
                resolver.releasePersistableUriPermission(uri, WRITE_PERMISSION)
            }
            true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Unable to release a download permission", failure)
            false
        }
    }

    companion object {
        private const val TAG = "WebDownloadFile"
        private const val WRITE_PERMISSION = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private const val MAXIMUM_NAME_LENGTH = 180
        private const val UNKNOWN_TYPE = "application/octet-stream"
        private val UNSAFE_CHARACTERS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

        private fun String.prefix(limit: Int): String =
            take(limit).let { part -> if (part.lastOrNull()?.isHighSurrogate() == true) part.dropLast(1) else part }

        fun safeName(suggested: String): String {
            val name = suggested.replace(UNSAFE_CHARACTERS, "_").trim().trimStart('.')
            if (name.isBlank()) return "download"
            if (name.length <= MAXIMUM_NAME_LENGTH) return name
            val extension = name.substringAfterLast('.', "").prefix(MAXIMUM_NAME_LENGTH / 4)
            if (extension.isEmpty()) return name.prefix(MAXIMUM_NAME_LENGTH)
            return "${name.prefix(MAXIMUM_NAME_LENGTH - extension.length - 1)}.$extension"
        }

        fun createIntent(name: String): Intent {
            val extension = name.substringAfterLast('.', "").lowercase()
            return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: UNKNOWN_TYPE
                putExtra(Intent.EXTRA_TITLE, name)
            }
        }
    }
}
