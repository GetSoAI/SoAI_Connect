// HTTP clients for discovery and approved server connections for network/HttpClientFactory.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import android.annotation.SuppressLint
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

object HttpClientFactory {

    private fun baseBuilder() = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)

    private fun tlsBuilder(trustManager: X509TrustManager): OkHttpClient.Builder {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        return baseBuilder().sslSocketFactory(context.socketFactory, trustManager)
    }

    fun create(): OkHttpClient = baseBuilder()
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    fun createDiscoveryTlsReader(onCertificate: (X509Certificate) -> Unit = {}): OkHttpClient {
        return tlsBuilder(DiscoveryReaderTrustManager(onCertificate))
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    internal fun createPinnedRest(connection: ServerConnection?): OkHttpClient {
        return createPinnedBuilder(connection)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(REST_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    internal fun createPinnedWebSocket(connection: ServerConnection): OkHttpClient {
        return createPinnedBuilder(connection)
            .readTimeout(WEBSOCKET_HANDSHAKE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .pingInterval(WEBSOCKET_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private fun createPinnedBuilder(connection: ServerConnection?): OkHttpClient.Builder {
        val fingerprint = connection?.fingerprint ?: return baseBuilder()
        val trustManager = PinnedFingerprintTrustManager(fingerprint)
        return tlsBuilder(trustManager).hostnameVerifier { _, session ->
            val certificate = try {
                session.peerCertificates.firstOrNull() as? X509Certificate
            } catch (_: SSLPeerUnverifiedException) {
                null
            }
            certificate != null && trustManager.matchesFingerprint(certificate)
        }
    }

    private const val CONNECT_TIMEOUT_SECONDS = 10L
    private const val READ_TIMEOUT_SECONDS = 10L
    private const val WRITE_TIMEOUT_SECONDS = 10L
    private const val REST_CALL_TIMEOUT_SECONDS = 20L
    private const val WEBSOCKET_PING_INTERVAL_SECONDS = 30L
    private const val WEBSOCKET_HANDSHAKE_TIMEOUT_SECONDS = 20L
}

@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private class DiscoveryReaderTrustManager(private val onCertificate: (X509Certificate) -> Unit) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw SSLPeerUnverifiedException("Client certificates are not supported")
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        chain.firstOrNull()?.let(onCertificate)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
