// Unauthenticated TLS inspection before page loading for network/ServerCertificateInspection.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import java.io.IOException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class ServerIdentityException : IOException("Server identity does not match the saved connection")

internal class ServerUnavailableException(val retryAfterMillis: Long?) : IOException("Server temporarily unavailable")

private fun verifyServerIdentity(response: Response, connection: ServerConnection) {
    if (response.code != 200) {
        if (isTransientHttpStatus(response.code)) {
            throw ServerUnavailableException(retryAfterMillis(response.header("Retry-After")))
        }
        throw ServerIdentityException()
    }
    val endpoint = DiscoveryPayloadParser.parse(readBoundedBody(response, MAX_HEALTH_BODY_BYTES))
    if (endpoint == null || !connection.matches(endpoint)) throw ServerIdentityException()
}

internal suspend fun ServerConnection.verify(client: OkHttpClient) {
    executeHttpCall(client, healthRequest(url)) { response -> verifyServerIdentity(response, this) }
}

internal fun healthRequest(serverUrl: String): Request =
    Request.Builder().url("${serverUrl.trimEnd('/')}/api/v1/system/health")
        .header("Accept", "application/json").get().build()

internal suspend fun unapprovedServerCertificate(
    serverUrl: String,
    verifiedClient: OkHttpClient = HttpClientFactory.create().newBuilder()
        .callTimeout(CERTIFICATE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build(),
    expected: ServerConnection? = null,
    inspectionClientFactory: ((X509Certificate) -> Unit) -> OkHttpClient = HttpClientFactory::createDiscoveryTlsReader
): X509Certificate? {
    try {
        return withContext(Dispatchers.IO) {
            val request = healthRequest(serverUrl)
            try {
                executeHttpCall(verifiedClient, request) { response ->
                    if (expected != null) verifyServerIdentity(response, expected)
                }
                return@withContext null
            } catch (exception: IOException) {
                if (!request.isHttps || !isTlsVerificationFailure(exception)) throw exception
            }
            val certificate = AtomicReference<X509Certificate>()
            val inspectionClient = inspectionClientFactory(certificate::set).newBuilder()
                .callTimeout(CERTIFICATE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
            try {
                executeHttpCall(inspectionClient, request) { response ->
                    if (expected != null) verifyServerIdentity(response, expected)
                    certificate.get() ?: throw SSLPeerUnverifiedException("Server certificate is unavailable")
                }
            } finally {
                HttpClientRelease.release(inspectionClient)
            }
        }
    } finally {
        HttpClientRelease.release(verifiedClient)
    }
}

private const val CERTIFICATE_CALL_TIMEOUT_SECONDS = 20L
