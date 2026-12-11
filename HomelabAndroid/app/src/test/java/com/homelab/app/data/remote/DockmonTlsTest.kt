package com.homelab.app.data.remote

import com.homelab.app.data.security.HomelabCertificateTrust
import io.mockk.every
import io.mockk.mockk
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DockmonTlsTest {

    private val baseClient = OkHttpClient()

    // DockMon's default certificate is issued for localhost only.
    private fun certificate(bytes: String): X509Certificate = mockk {
        every { encoded } returns bytes.toByteArray()
        every { subjectAlternativeNames } returns null
    }

    private fun sessionWith(certificate: X509Certificate): SSLSession = mockk {
        every { peerCertificates } returns arrayOf(certificate)
    }

    @Test
    fun `keeps the regular client when no fingerprint is pinned`() {
        assertSame(baseClient, DockmonTls.withPinnedHostname(baseClient, null))
        assertSame(baseClient, DockmonTls.withPinnedHostname(baseClient, "  "))
    }

    @Test
    fun `accepts the pinned certificate whatever the host name`() {
        val pinned = certificate("dockmon-self-signed")
        val pin = HomelabCertificateTrust.computeSha256Fingerprint(pinned)
        val client = DockmonTls.withPinnedHostname(baseClient, pin.chunked(2).joinToString(":").lowercase())

        assertTrue(client.hostnameVerifier.verify("dockmon.tailnet.ts.net", sessionWith(pinned)))
        assertTrue(client.hostnameVerifier.verify("100.64.0.12", sessionWith(pinned)))
    }

    @Test
    fun `refuses any other certificate for that host`() {
        val pinned = certificate("dockmon-self-signed")
        val other = certificate("someone-else")
        val client = DockmonTls.withPinnedHostname(baseClient, HomelabCertificateTrust.computeSha256Fingerprint(pinned))

        assertFalse(client.hostnameVerifier.verify("dockmon.tailnet.ts.net", sessionWith(other)))
    }

    @Test
    fun `refuses a session without a verified peer`() {
        val pinned = certificate("dockmon-self-signed")
        val client = DockmonTls.withPinnedHostname(baseClient, HomelabCertificateTrust.computeSha256Fingerprint(pinned))
        val session = mockk<SSLSession> { every { peerCertificates } throws SSLPeerUnverifiedException("none") }

        assertFalse(client.hostnameVerifier.verify("dockmon.tailnet.ts.net", session))
    }
}
