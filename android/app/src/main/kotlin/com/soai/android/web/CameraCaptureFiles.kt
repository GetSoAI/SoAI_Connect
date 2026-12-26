// SPDX-License-Identifier: MIT

package com.soai.android.web

import android.util.Log
import java.io.File

internal object CameraCaptureFiles {
    const val DIRECTORY = "captures"
    private const val PREFIX = "soai_capture_"
    private const val SUFFIX = ".jpg"
    private const val STALE_AFTER_MILLIS = 24L * 60L * 60L * 1000L

    fun create(directory: File): File = File.createTempFile(PREFIX, SUFFIX, directory)

    fun savedCapture(directory: File, name: String?): File? {
        if (name == null || File(name).name != name || !name.startsWith(PREFIX) ||
            !name.endsWith(SUFFIX)
        ) return null
        return File(directory, name)
    }

    fun remove(file: File) {
        if (!file.delete() && file.exists()) Log.w("CameraCaptureFiles", "Unable to remove a temporary capture")
    }

    fun pruneStale(directory: File, nowMillis: Long) {
        captures(directory)
            .filter { file -> nowMillis - file.lastModified() > STALE_AFTER_MILLIS }
            .forEach(::remove)
    }

    fun deleteAll(directory: File) {
        captures(directory).forEach(::remove)
    }

    private fun captures(directory: File): List<File> {
        return directory.listFiles { file ->
            file.isFile && file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX)
        }?.toList().orEmpty()
    }
}
