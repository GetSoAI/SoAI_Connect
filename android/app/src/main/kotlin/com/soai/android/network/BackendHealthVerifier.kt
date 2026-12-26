// Typed backend health and endpoint verification for network/BackendHealthVerifier.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val MAX_HEALTH_BODY_BYTES = 64L * 1024L
internal const val SOAI_PRODUCT_MARKER = "soai"

internal sealed interface DiscoveryProbe<out Value> {
    data class Available<Value>(val value: Value) : DiscoveryProbe<Value>
    sealed interface Failure : DiscoveryProbe<Nothing>
    data object Rejected : Failure
    data object TemporarilyUnavailable : Failure
    data object Unreachable : Failure
}

internal data class HealthCheck(val endpoint: RuntimeEndpointPayload, val tlsStatus: TlsStatus)

internal class BackendHealthVerifier(
    private val httpClient: OkHttpClient,
    private val tlsReaderClient: OkHttpClient,
    private val timeoutMillis: Long = 6_000L
) {
    private suspend fun <Value> probe(
        request: Request,
        inspectFailure: (Exception) -> Boolean,
        consume: (Response, TlsStatus) -> Value
    ): Value? {
        suspend fun read(client: OkHttpClient, status: TlsStatus) = withTimeoutOrNull(timeoutMillis) {
            executeHttpCall(client, request) { response -> consume(response, status) }
        }
        return try {
            read(httpClient, if (request.isHttps) TlsStatus.TRUSTED else TlsStatus.NONE)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (!request.isHttps || !inspectFailure(failure)) throw failure
            read(tlsReaderClient, TlsStatus.UNTRUSTED)
        }
    }

    suspend fun readDiscovery(request: Request): RuntimeEndpointPayload? {
        val body = try {
            probe(request, { it is IOException && isTlsVerificationFailure(it) }) { response, _ ->
                if (response.code != 200) null else readBoundedBody(response, MAX_DISCOVERY_BODY_BYTES)
            }
        } catch (_: IOException) {
            null
        }
        return DiscoveryPayloadParser.parse(body)
    }

    suspend fun verifyHealth(serverUrl: String): DiscoveryProbe<HealthCheck> {
        val request = healthRequest(serverUrl)
        return try {
            probe(request, ::isTlsVerificationFailure, ::buildHealthCheck) ?: DiscoveryProbe.Unreachable
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            DiscoveryProbe.Unreachable
        }
    }

    private fun buildHealthCheck(response: Response, tlsStatus: TlsStatus): DiscoveryProbe<HealthCheck> {
        if (response.code == 503 && isTypedTransientSoAIResponse(readBoundedBody(response, MAX_HEALTH_BODY_BYTES))) {
            return DiscoveryProbe.TemporarilyUnavailable
        }
        if (response.code != 200) return DiscoveryProbe.Rejected
        val endpoint = DiscoveryPayloadParser.parse(readBoundedBody(response, MAX_HEALTH_BODY_BYTES))
            ?: return DiscoveryProbe.Rejected
        return DiscoveryProbe.Available(HealthCheck(endpoint, tlsStatus))
    }

    private fun isTypedTransientSoAIResponse(body: String?): Boolean {
        if (body.isNullOrBlank()) return false
        val errorCode = try {
            parseJsonObject(body).optJSONObject("error")?.opt("code") as? String
        } catch (_: Exception) {
            null
        }
        return errorCode in TRANSIENT_SOAI_ERROR_CODES
    }

    private companion object {
        const val MAX_DISCOVERY_BODY_BYTES = 64L * 1024L
        val TRANSIENT_SOAI_ERROR_CODES = setOf("server_not_ready", "server_shutting_down")
    }
}
