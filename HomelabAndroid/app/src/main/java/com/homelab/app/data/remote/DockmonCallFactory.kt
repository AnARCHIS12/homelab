package com.homelab.app.data.remote

import com.homelab.app.data.repository.ServiceInstancesRepository
import com.homelab.app.data.security.HomelabCertificateTrust
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Call factory used only by DockMon.
 *
 * DockMon serves a self-signed certificate issued for `localhost`, whatever address it is reached
 * through. When the instance pins that certificate's fingerprint, the host name is accepted for
 * that exact certificate only; the pinning trust manager has already refused any other one.
 * Without a fingerprint the client is the regular one, unchanged.
 */
@Singleton
class DockmonCallFactory @Inject constructor(
    private val tlsClientSelector: TlsClientSelector,
    private val serviceInstancesRepository: ServiceInstancesRepository
) : Call.Factory {

    override fun newCall(request: Request): Call {
        val instance = request.header(INSTANCE_ID_HEADER)?.let {
            runBlocking { serviceInstancesRepository.getInstance(it) }
        }
        val client = if (instance != null) {
            DockmonTls.withPinnedHostname(tlsClientSelector.clientForInstance(instance), instance.customCertFingerprint)
        } else {
            tlsClientSelector.clientForUrl(request.url)
        }
        return client.newCall(request.newBuilder().removeHeader(TlsRoutingCallFactory.ALLOW_SELF_SIGNED_HEADER).build())
    }

    private companion object {
        const val INSTANCE_ID_HEADER = "X-Homelab-Instance-Id"
    }
}

/** DockMon-only TLS adjustment, shared by the login check and the API calls. */
object DockmonTls {

    private val clients = ConcurrentHashMap<String, OkHttpClient>()

    /**
     * Returns [client] unchanged without a fingerprint. With one, keeps the standard host name
     * check and also accepts a session whose leaf certificate is exactly the pinned one.
     */
    fun withPinnedHostname(client: OkHttpClient, fingerprint: String?): OkHttpClient {
        val pin = normalize(fingerprint) ?: return client
        return clients.computeIfAbsent("${System.identityHashCode(client)}_$pin") {
            val standard = client.hostnameVerifier
            client.newBuilder()
                .hostnameVerifier(HostnameVerifier { host, session -> standard.verify(host, session) || leafIs(session, pin) })
                .build()
        }
    }

    private fun leafIs(session: SSLSession?, pin: String): Boolean {
        // A session without a verified peer has no certificate: refuse.
        val leaf = runCatching { session?.peerCertificates?.firstOrNull() as? X509Certificate }.getOrNull() ?: return false
        return HomelabCertificateTrust.computeSha256Fingerprint(leaf) == pin
    }

    private fun normalize(fingerprint: String?): String? =
        fingerprint?.replace(":", "")?.replace(" ", "")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
}
