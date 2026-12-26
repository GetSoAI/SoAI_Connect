// Origin-bound temporary certificate trust and effective trust selection for network/SessionCertificateTrust.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

internal sealed interface SavedCertificate {
    data object Absent : SavedCertificate
    data object Invalid : SavedCertificate
    class Binding(val origin: String, val instanceId: String, val fingerprint: String) : SavedCertificate

    companion object {
        fun classify(
            origin: String?, instanceId: String?, storedOrigin: Any?, storedInstanceId: Any?, fingerprint: Any?
        ): SavedCertificate {
            if (storedOrigin == null && storedInstanceId == null && fingerprint == null) return Absent
            if (storedOrigin !is String || storedInstanceId !is String || storedInstanceId.isBlank()) return Invalid
            val normalized = ServerOrigin.normalize(storedOrigin) ?: return Invalid
            if (!normalized.startsWith("https://") || !ServerOrigin.matchesStoredOrigin(normalized, storedOrigin)) return Invalid
            if (!ServerCertificatePin.isApplicable(origin, instanceId, storedOrigin, storedInstanceId)) return Absent
            if (fingerprint !is String || !ServerCertificatePin.isValidFingerprint(fingerprint)) return Invalid
            return Binding(storedOrigin, storedInstanceId, fingerprint)
        }
    }
}

object SessionCertificateTrust {
    private var approved: SavedCertificate.Binding? = null

    @Synchronized
    fun remember(origin: String, instanceId: String, fingerprint: String) {
        if (!ServerCertificatePin.isValidFingerprint(fingerprint)) return
        if (origin.isBlank() || instanceId.isBlank()) return
        approved = SavedCertificate.Binding(origin, instanceId, ServerCertificatePin.normalizeFingerprint(fingerprint))
    }

    @Synchronized
    fun clear() {
        approved = null
    }

    fun fingerprintFor(serverOrigin: String?, serverInstanceId: String?): String? =
        matchingApproval(serverOrigin, serverInstanceId)?.fingerprint

    @Synchronized
    private fun matchingApproval(origin: String?, instanceId: String?): SavedCertificate.Binding? =
        approved?.takeIf { binding ->
            ServerCertificatePin.isApplicable(origin, instanceId, binding.origin, binding.instanceId)
        }

    fun invalidSavedPin(
        origin: String?, instanceId: String?, storedOrigin: String?, storedInstanceId: String?, fingerprint: String?
    ): Boolean =
        SavedCertificate.classify(origin, instanceId, storedOrigin, storedInstanceId, fingerprint) == SavedCertificate.Invalid

    internal fun resolve(origin: String, instanceId: String, saved: SavedCertificate): SavedCertificate {
        if (saved == SavedCertificate.Invalid) return saved
        return matchingApproval(origin, instanceId) ?: saved
    }
}
