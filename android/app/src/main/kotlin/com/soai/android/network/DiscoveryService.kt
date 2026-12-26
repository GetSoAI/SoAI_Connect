// SPDX-License-Identifier: MIT

package com.soai.android.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class DiscoveryResult(
    val serverUrl: String,
    val port: Int,
    val scheme: String,
    val tlsStatus: TlsStatus,
    val instanceId: String,
    val instanceName: String?,
    val version: String,
    val preferredPort: Int,
    val fallbackActive: Boolean,
    val cleartextToPublicHost: Boolean,
    val requestedScheme: String? = null
)

enum class TlsStatus {
    NONE,
    TRUSTED,
    UNTRUSTED
}

class DiscoveryService(
    private val httpClient: OkHttpClient,
    private val discoveryTlsReaderClient: OkHttpClient,
    private val discoveryPorts: List<Int> = DISCOVERY_PORTS
) {

    init {
        for (client in listOf(httpClient, discoveryTlsReaderClient)) {
            val dispatcher = client.dispatcher
            dispatcher.maxRequestsPerHost = maxOf(dispatcher.maxRequestsPerHost, discoveryPorts.size)
        }
    }

    private val healthVerifier = BackendHealthVerifier(httpClient, discoveryTlsReaderClient)

    fun close() {
        HttpClientRelease.release(httpClient, discoveryTlsReaderClient)
    }

    suspend fun discover(
        input: String,
        targetInstanceId: String? = null
    ): DiscoveryResult = withContext(Dispatchers.IO) {
        if (DiscoveryInputParser.hasIpv6ZoneIdentifier(input)) {
            throw DiscoveryException(DiscoveryFailureReason.IPV6_ZONE_UNSUPPORTED)
        }
        val parsed = DiscoveryInputParser.parse(input)
        if (parsed.hostname.isBlank()) {
            throw DiscoveryException(DiscoveryFailureReason.INVALID_ADDRESS)
        }
        val explicitPort = parsed.explicitPort
        val result = if (explicitPort != null) {
            probeBackendWithSchemes(parsed.hostname, explicitPort, parsed.preferredScheme)
        } else {
            discoverFromPorts(parsed.hostname, parsed.preferredScheme, targetInstanceId)
        }
        result.copy(requestedScheme = parsed.preferredScheme)
    }

    private suspend fun discoverFromPorts(
        hostname: String,
        preferredScheme: String?,
        targetInstanceId: String?
    ): DiscoveryResult = supervisorScope {
        val deferreds = discoveryPorts.map { port ->
            async {
                try {
                    probeDiscoveryPort(hostname, port, preferredScheme)
                } catch (e: CancellationException) {
                    throw e
                } catch (exception: Exception) {
                    Log.w(TAG, "Discovery port $port failed for $hostname", exception)
                    null
                }
            }
        }
        val portProbes = deferreds.mapNotNull { it.await() }
        val candidates = portProbes.mapNotNull { it.result }
        when (val selection = DiscoveryEndpointSelector.select(candidates, targetInstanceId)) {
            is DiscoverySelection.Selected -> selection.endpoint
            is DiscoverySelection.Ambiguous -> throw DiscoveryException(
                DiscoveryFailureReason.AMBIGUOUS,
                selection.endpoints.joinToString(", ") { it.serverUrl }
            )
            DiscoverySelection.NotFound -> {
                val matchingTransientEndpoint = portProbes.any { probe ->
                    probe.transientInstanceId != null &&
                        (targetInstanceId.isNullOrBlank() || probe.transientInstanceId == targetInstanceId)
                }
                val reason = if (matchingTransientEndpoint) {
                    DiscoveryFailureReason.TEMPORARILY_UNAVAILABLE
                } else {
                    DiscoveryFailureReason.NOT_FOUND
                }
                throw DiscoveryException(reason, hostname)
            }
        }
    }

    private data class DiscoveryPortProbe(
        val result: DiscoveryResult?,
        val transientInstanceId: String?
    )

    private suspend fun probeDiscoveryPort(
        hostname: String,
        port: Int,
        preferredScheme: String?
    ): DiscoveryPortProbe {
        var transientInstanceId: String? = null
        for (scheme in buildPreferredSchemeList(preferredScheme)) {
            val probe = probeDiscoveryPayload(hostname, port, scheme)
            if (probe.result != null) return probe
            transientInstanceId = transientInstanceId ?: probe.transientInstanceId
        }
        return DiscoveryPortProbe(result = null, transientInstanceId = transientInstanceId)
    }

    private suspend fun probeDiscoveryPayload(
        hostname: String,
        port: Int,
        scheme: String
    ): DiscoveryPortProbe {
        val payload = fetchDiscoveryPayload(hostname, port, scheme)
            ?: return DiscoveryPortProbe(result = null, transientInstanceId = null)
        val probe = probeBackend(hostname, payload.port, payload.scheme)
        val result = (probe as? DiscoveryProbe.Available)?.value?.takeIf { candidate ->
            candidate.instanceId == payload.instanceId &&
                candidate.scheme == payload.scheme &&
                candidate.port == payload.port &&
                candidate.preferredPort == payload.preferredPort &&
                candidate.fallbackActive == payload.fallbackActive
        }
        return DiscoveryPortProbe(
            result = result,
            transientInstanceId = payload.instanceId.takeIf {
                probe == DiscoveryProbe.TemporarilyUnavailable
            }
        )
    }

    private suspend fun fetchDiscoveryPayload(
        hostname: String,
        port: Int,
        scheme: String
    ): RuntimeEndpointPayload? {
        val serverUrl = DiscoveryInputParser.serverUrl(scheme, hostname, port)
        return healthVerifier.readDiscovery(Request.Builder().url("$serverUrl/").get().build())
    }

    private suspend fun probeBackendWithSchemes(hostname: String, port: Int, preferredScheme: String?): DiscoveryResult {
        val endpointResponseSchemes = mutableListOf<String>()
        var deferredFallback: DiscoveryResult? = null
        var transientSoAIFailure = false
        for (scheme in buildPreferredSchemeList(preferredScheme)) {
            val probe = probeBackend(hostname, port, scheme)
            when (probe) {
                is DiscoveryProbe.Available -> return probe.value
                DiscoveryProbe.Unreachable -> continue
                DiscoveryProbe.TemporarilyUnavailable -> transientSoAIFailure = true
                DiscoveryProbe.Rejected -> Unit
            }
            endpointResponseSchemes.add(scheme)
            if (preferredScheme != null) {
                val discovered = probeDiscoveryPayload(hostname, port, scheme)
                if (discovered.result?.scheme == scheme) return discovered.result
                transientSoAIFailure = transientSoAIFailure || discovered.transientInstanceId != null
                deferredFallback = deferredFallback ?: discovered.result
            }
        }

        deferredFallback?.let { return it }
        if (preferredScheme == null && endpointResponseSchemes.isNotEmpty()) {
            for (scheme in endpointResponseSchemes) {
                val discovered = probeDiscoveryPayload(hostname, port, scheme)
                discovered.result?.let { return it }
                transientSoAIFailure = transientSoAIFailure || discovered.transientInstanceId != null
            }
        }
        if (transientSoAIFailure) {
            throw DiscoveryException(DiscoveryFailureReason.TEMPORARILY_UNAVAILABLE, "$hostname:$port")
        }
        if (endpointResponseSchemes.isNotEmpty()) {
            throw DiscoveryException(DiscoveryFailureReason.NOT_SOAI_SERVER, "$hostname:$port")
        }
        throw DiscoveryException(DiscoveryFailureReason.NOT_REACHABLE, "$hostname:$port")
    }

    private suspend fun probeBackend(
        hostname: String,
        port: Int,
        scheme: String
    ): DiscoveryProbe<DiscoveryResult> {
        val serverUrl = DiscoveryInputParser.serverUrl(scheme, hostname, port)
        val health = when (val probe = healthVerifier.verifyHealth(serverUrl)) {
            is DiscoveryProbe.Available -> probe.value
            is DiscoveryProbe.Failure -> return probe
        }
        val endpoint = health.endpoint
        if (!endpoint.matches(scheme, port)) return DiscoveryProbe.Rejected
        return DiscoveryProbe.Available(
            DiscoveryResult(
                serverUrl = serverUrl,
                port = port,
                scheme = scheme,
                tlsStatus = health.tlsStatus,
                instanceId = endpoint.instanceId,
                instanceName = endpoint.instanceName,
                version = endpoint.version,
                preferredPort = endpoint.preferredPort,
                fallbackActive = endpoint.fallbackActive,
                cleartextToPublicHost = scheme == "http" &&
                    !CleartextPolicy.allowsCleartext(hostname)
            )
        )
    }

    internal fun buildPreferredSchemeList(preferredScheme: String?): List<String> {
        val schemes = listOf("http", "https")
        val preferred = preferredScheme?.lowercase()?.takeIf { it in schemes } ?: return schemes
        return if (preferred == "http") listOf("http", "https") else listOf("https", "http")
    }

    companion object {
        private const val TAG = "DiscoveryService"
        private val DISCOVERY_PORTS = listOf(7950, 7951, 7952, 7953, 7954, 7955, 7956, 7957, 7958, 7959, 7960)
    }
}
