package com.homelab.app.util

import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CertificateProblemTest {

    private fun handshake(cause: Throwable) = SSLHandshakeException("handshake").apply { initCause(cause) }

    @Test
    fun `recognizes a certificate issued for another address`() {
        val error = SSLPeerUnverifiedException("Hostname 192.168.1.104 not verified: certificate: sha256/x")

        assertEquals(CertificateProblem.NAME_MISMATCH, CertificateProblem.of(error))
    }

    @Test
    fun `recognizes a wrong fingerprint`() {
        val error = handshake(CertificateException("Certificate pinning failure. None of the presented certificates"))

        assertEquals(CertificateProblem.FINGERPRINT_MISMATCH, CertificateProblem.of(error))
    }

    @Test
    fun `recognizes an untrusted certificate, even wrapped by a repository`() {
        val error = IllegalStateException("login failed", handshake(CertificateException("Trust anchor not found")))

        assertEquals(CertificateProblem.UNTRUSTED, CertificateProblem.of(error))
    }

    @Test
    fun `leaves ordinary network errors alone`() {
        assertNull(CertificateProblem.of(IOException("Connection reset")))
        assertNull(CertificateProblem.of(SSLHandshakeException("Connection closed by peer")))
        assertNull(CertificateProblem.of(null))
    }
}
