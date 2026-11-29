package com.homelab.app.data.remote

import com.homelab.app.data.repository.ServiceInstancesRepository
import com.homelab.app.data.security.HomelabCertificateTrust
import com.homelab.app.domain.model.ServiceInstance
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

@Singleton
class TlsClientSelector @Inject constructor(
    private val serviceInstancesRepository: ServiceInstancesRepository,
    private val secureClient: OkHttpClient
) {
    private val clientCache = ConcurrentHashMap<String, OkHttpClient>()

    // Fingerprints typed in the login form, keyed by HTTPS origin, while a login is running.
    // An empty value means that the form deliberately carries no fingerprint.
    private val loginPins = ConcurrentHashMap<String, String>()

    /**
     * Applies the fingerprint entered in the login form to [urls] until the result is closed,
     * since no saved instance exists yet to carry it.
     */
    fun beginLogin(urls: List<String>, fingerprint: String): AutoCloseable {
        val origins = urls.mapNotNull { it.toHttpUrlOrNull()?.takeIf(HttpUrl::isHttps)?.origin() }
        val pin = fingerprint.trim()
        origins.forEach { loginPins[it] = pin }
        // Only drop our own value, so an overlapping login keeps its fingerprint.
        return AutoCloseable { origins.forEach { loginPins.remove(it, pin) } }
    }

    /**
     * Client for a request that is not tied to an instance id: login, token validation or
     * session refresh. The certificate trust is resolved from the request origin.
     */
    fun clientForUrl(url: HttpUrl): OkHttpClient {
        if (!url.isHttps) return secureClient
        val origin = url.origin()
        val loginPin = loginPins[origin]
        val trustSource = if (loginPin != null) {
            loginPin.takeIf { it.isNotEmpty() }?.let { pinnedLoginInstance(url, it) }
        } else {
            runBlocking { serviceInstancesRepository.getAllInstances() }
                .firstOrNull { it.hasCustomTrust() && it.servesOrigin(origin) }
        }
        return clientForInstance(trustSource)
    }

    private fun pinnedLoginInstance(url: HttpUrl, fingerprint: String) = ServiceInstance(
        id = "login-${url.host}-${url.port}",
        type = com.homelab.app.util.ServiceType.UNKNOWN,
        label = "Transient connection",
        url = url.toString(),
        customCertFingerprint = fingerprint
    )

    private fun ServiceInstance.hasCustomTrust(): Boolean =
        !customCertFingerprint.isNullOrBlank() || !customCertificatePem.isNullOrBlank()

    private fun ServiceInstance.servesOrigin(origin: String): Boolean =
        listOfNotNull(url, fallbackUrl).any { it.toHttpUrlOrNull()?.origin() == origin }

    private fun HttpUrl.origin(): String = "$scheme://$host:$port"

    fun clientForInstance(instance: ServiceInstance?): OkHttpClient {
        if (instance == null) return secureClient
        val cacheKey = "${instance.id}_${instance.customCertFingerprint}_${instance.customCertificatePem?.hashCode()}_${instance.allowHttp}"
        return clientCache.computeIfAbsent(cacheKey) {
            val builder = secureClient.newBuilder()
            HomelabCertificateTrust.configureTlsForInstance(builder, instance)
            if (!instance.allowHttp) {
                builder.addInterceptor { chain ->
                    val request = chain.request()
                    if (!request.isHttps) {
                        throw SecurityException("Cleartext HTTP traffic is blocked for instance ${instance.label}")
                    }
                    chain.proceed(request)
                }
            }
            builder.build()
        }
    }

    fun forAllowSelfSigned(allowSelfSigned: Boolean, requestUrl: String? = null): OkHttpClient {
        // HTTPS keeps the normal client (important for public reverse proxies) unless
        // an explicit certificate fingerprint applies to this origin.
        val url = requestUrl?.toHttpUrlOrNull() ?: return secureClient
        if (url.isHttps) return clientForUrl(url)

        // HTTP is allowed only for an explicitly supplied http:// URL. The platform
        // cleartext policy is enabled globally so this per-request guard remains the
        // single opt-in boundary; certificate validation is never weakened here.
        val transientInstance = ServiceInstance(
            id = "login-${url.host}-${url.port}",
            type = com.homelab.app.util.ServiceType.UNKNOWN,
            label = "Transient connection",
            url = url.toString(),
            allowHttp = url.scheme == "http"
        )
        return clientForInstance(transientInstance)
    }

    suspend fun forInstance(instanceId: String): OkHttpClient {
        val instance = serviceInstancesRepository.getInstance(instanceId)
        return clientForInstance(instance)
    }
}
