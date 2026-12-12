package com.homelab.app.util

import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Why a secure connection was refused because of the server certificate. It only explains the
 * refusal to the user: it has no part in deciding whether a certificate is accepted.
 */
enum class CertificateProblem {
    NAME_MISMATCH,
    FINGERPRINT_MISMATCH,
    UNTRUSTED;

    companion object {
        fun of(error: Throwable?): CertificateProblem? {
            val causes = generateSequence(error) { it.cause }.take(10).toList()
            return when {
                causes.any { it is SSLPeerUnverifiedException && it.message.orEmpty().contains("not verified") } ->
                    NAME_MISMATCH
                causes.any { it is CertificateException && it.message.orEmpty().startsWith("Certificate pinning failure") } ->
                    FINGERPRINT_MISMATCH
                causes.any { it is CertificateException } -> UNTRUSTED
                else -> null
            }
        }
    }
}
