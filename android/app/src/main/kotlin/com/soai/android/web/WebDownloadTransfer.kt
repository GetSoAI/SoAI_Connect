// Download framing, flow control and terminal ownership for web/WebDownloadTransfer.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.web

import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

internal class WebDownloadTransfer(private val request: WebDownloadMessage.Request) {
    private val frames = Channel<ByteArray>(1)
    private var waiting = false
    private var sequence = 0
    var written = 0L
        private set
    var finalizing = false
        private set
    private var cancelled = false

    suspend fun writeTo(output: OutputStream, acknowledge: suspend (Int) -> Boolean): Boolean {
        var count = 0
        output.use {
            while (acknowledge(count)) {
                val frame = nextFrame() ?: return false
                if (frame.isEmpty()) return true
                count = frame.size - HEADER_BYTES
                output.write(frame, HEADER_BYTES, count)
            }
        }
        return false
    }

    fun ready(writtenBytes: Int): Boolean {
        if (cancelled || finalizing || waiting) return false
        written += writtenBytes
        waiting = true
        return true
    }

    fun offer(bytes: ByteArray): Boolean {
        if (!waiting || bytes.size !in (HEADER_BYTES + 1)..(HEADER_BYTES + MAX_CHUNK_BYTES)) return false
        val header = ByteBuffer.wrap(bytes)
        if (header.int != request.id || header.int != sequence) return false
        val length = bytes.size - HEADER_BYTES
        if (request.size != null && length > request.size - written) return false
        sequence++
        waiting = false
        return frames.trySend(bytes).isSuccess
    }

    fun finish(size: Long): Boolean {
        if (!waiting || written != size || (request.size != null && request.size != size)) return false
        waiting = false
        finalizing = true
        return frames.trySend(ByteArray(0)).isSuccess
    }

    fun cancel(): Boolean {
        if (finalizing || cancelled) return false
        cancelled = true
        waiting = false
        frames.cancel()
        return true
    }

    suspend fun nextFrame(): ByteArray? {
        val received = withTimeoutOrNull(90_000L) { frames.receiveCatching() }
            ?: throw InterruptedIOException("Download inactive")
        return received.getOrNull()
    }

    companion object {
        const val HEADER_BYTES = 8
        private const val MAX_CHUNK_BYTES = 512 * 1024
    }
}

internal enum class DownloadOutcome(val cleanup: DownloadCleanup) {
    INTERRUPTED(DownloadCleanup.ACKNOWLEDGE),
    PARTIAL(DownloadCleanup.REMOVE_PARTIAL),
    UNCONFIRMED(DownloadCleanup.ACKNOWLEDGE),
    SAVED(DownloadCleanup.ACKNOWLEDGE)
}

internal enum class DownloadCleanup {
    REMOVE_PARTIAL, ACKNOWLEDGE;

    fun afterRemoval(remove: () -> Boolean): DownloadCleanup =
        if (this == REMOVE_PARTIAL && !remove()) REMOVE_PARTIAL else ACKNOWLEDGE
}
