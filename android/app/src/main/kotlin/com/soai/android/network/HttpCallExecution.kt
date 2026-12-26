// Cancellable HTTP response consumption and bounded network reads for network/HttpCallExecution.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.security.cert.CertificateException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal suspend fun <ResponseValue> executeHttpCall(
    client: OkHttpClient,
    request: Request,
    consumeResponse: (Response) -> ResponseValue
): ResponseValue {
    return suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, failure: IOException) {
                if (continuation.isCancelled) return
                continuation.resumeWithException(failure)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                try {
                    val result = response.use(consumeResponse)
                    continuation.resume(result)
                } catch (exception: Exception) {
                    if (!continuation.isCancelled) continuation.resumeWithException(exception)
                }
            }
        })
    }
}

internal fun isTlsVerificationFailure(exception: Throwable): Boolean {
    var current: Throwable? = exception
    var handshake = false
    var interrupted = false
    while (current != null) {
        when (current) {
            is SSLPeerUnverifiedException -> return true
            is SSLHandshakeException -> handshake = true
            is CertificateException -> if (handshake) return true
            is EOFException, is InterruptedIOException, is SocketException -> interrupted = true
        }
        current = current.cause
    }
    return handshake && !interrupted
}

internal fun isTransientHttpStatus(status: Int) = status == 408 || status == 429 || status in 500..599

internal fun retryAfterMillis(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val normalized = value?.trim() ?: return null
    normalized.toLongOrNull()?.let { seconds ->
        if (seconds < 0) return null
        return seconds.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L
    }
    return try {
        (ZonedDateTime.parse(normalized, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli() - nowMillis).coerceAtLeast(0L)
    } catch (exception: DateTimeParseException) {
        null
    }
}

internal fun readBoundedBody(response: Response, maximumBytes: Long): String? {
    if (response.header("Content-Range") != null) return null
    val body = response.body ?: return null
    val contentLength = body.contentLength()
    if (contentLength > maximumBytes) return null
    val source = body.source()
    source.request(maximumBytes + 1L)
    if (source.buffer.size > maximumBytes || (contentLength >= 0 && source.buffer.size != contentLength)) return null
    val bytes = source.buffer.clone().readByteArray()
    return try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}
