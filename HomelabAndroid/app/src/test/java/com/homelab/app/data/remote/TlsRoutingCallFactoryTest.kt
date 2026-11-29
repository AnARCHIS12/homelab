package com.homelab.app.data.remote

import com.homelab.app.data.repository.ServiceInstancesRepository
import com.homelab.app.data.security.HomelabCertificateTrust
import com.homelab.app.domain.model.ServiceInstance
import com.homelab.app.util.ServiceType
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** Real TLS handshakes against a local server using a self-signed certificate. */
class TlsRoutingCallFactoryTest {

    private val repository = mockk<ServiceInstancesRepository>()
    private val selector = TlsClientSelector(repository, OkHttpClient())
    private val factory = TlsRoutingCallFactory(selector, repository)

    private lateinit var workDir: File
    private lateinit var server: SSLServerSocket
    private lateinit var url: String
    private lateinit var fingerprint: String
    private lateinit var serverCertificate: X509Certificate

    @Before
    fun startServer() {
        workDir = Files.createTempDirectory("tls-test").toFile()
        val password = randomPassword()
        val keyStore = selfSignedKeyStore(File(workDir, "server.p12"), password)
        serverCertificate = keyStore.getCertificate("server") as X509Certificate
        fingerprint = HomelabCertificateTrust.computeSha256Fingerprint(serverCertificate)
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(keyStore, password)
        startListening(keys)
        coEvery { repository.getAllInstances() } returns emptyList()
    }

    private fun startListening(keys: KeyManagerFactory) {
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        server = context.serverSocketFactory
            .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        url = "https://127.0.0.1:${server.localPort}/api2/json/version"
        serve(server)
    }

    @After
    fun stopServer() {
        server.close()
        workDir.deleteRecursively()
    }

    @Test
    fun `login without fingerprint rejects a self-signed certificate`() {
        selector.beginLogin(listOf(url), "").use {
            assertThrows(SSLException::class.java) { call() }
        }
    }

    @Test
    fun `login with the fingerprint typed in the form succeeds`() {
        val colonSeparated = fingerprint.chunked(2).joinToString(":").lowercase()
        selector.beginLogin(listOf(url), colonSeparated).use {
            assertEquals(200, call())
            selector.forAllowSelfSigned(true, url)
                .newCall(request()).execute().use { assertEquals(200, it.code) }
        }
    }

    @Test
    fun `login with a wrong fingerprint is rejected`() {
        selector.beginLogin(listOf(url), "AB".repeat(32)).use {
            assertThrows(SSLException::class.java) { call() }
        }
    }

    @Test
    fun `fingerprint no longer applies once the login is over`() {
        selector.beginLogin(listOf(url), fingerprint).close()

        assertThrows(SSLException::class.java) { call() }
    }

    @Test
    fun `fingerprint does not apply to another port of the same host`() {
        val otherPort = "https://127.0.0.1:${server.localPort + 1}/"

        selector.beginLogin(listOf(otherPort), fingerprint).use {
            assertThrows(SSLException::class.java) { call() }
        }
    }

    @Test
    fun `closing an older login keeps the fingerprint of a newer one`() {
        val older = selector.beginLogin(listOf(url), "AB".repeat(32))
        selector.beginLogin(listOf(url), fingerprint).use {
            older.close()
            assertEquals(200, call())
        }
    }

    @Test
    fun `attacker leaf followed by the pinned certificate is rejected`() {
        val password = randomPassword()
        val attacker = selfSignedKeyStore(File(workDir, "attacker.p12"), password)
        val genuine = HomelabCertificateTrust.computeSha256Fingerprint(
            attacker.getCertificate("server") as X509Certificate
        )
        val pinned = serverCertificate
        val forged = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "server", attacker.getKey("server", password), password,
                arrayOf(attacker.getCertificate("server"), pinned)
            )
        }
        server.close()
        startListening(
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                .apply { init(forged, password) }
        )

        assertNotEquals(genuine, fingerprint)
        selector.beginLogin(listOf(url), fingerprint).use {
            assertThrows(SSLException::class.java) { call() }
        }
    }

    @Test
    fun `pinned certificate does not bypass hostname verification`() {
        val otherName = url.replace("127.0.0.1", "localhost")

        selector.beginLogin(listOf(otherName), fingerprint).use {
            assertThrows(SSLPeerUnverifiedException::class.java) {
                factory.newCall(Request.Builder().url(otherName).build()).execute().close()
            }
        }
    }

    @Test
    fun `session refresh uses the fingerprint of the saved instance`() {
        coEvery { repository.getAllInstances() } returns listOf(savedInstance())

        assertEquals(200, call())
    }

    @Test
    fun `emptied fingerprint field overrides the saved one during login`() {
        coEvery { repository.getAllInstances() } returns listOf(savedInstance())

        selector.beginLogin(listOf(url), "").use {
            assertThrows(SSLException::class.java) { call() }
        }
    }

    private fun savedInstance() = ServiceInstance(
        id = "pve",
        type = ServiceType.PROXMOX,
        label = "Proxmox",
        url = url.substringBefore("/api2"),
        customCertFingerprint = fingerprint
    )

    private fun request(): Request = Request.Builder().url(url).build()

    private fun call(): Int = factory.newCall(request()).execute().use { it.code }

    private fun serve(server: SSLServerSocket) = thread(isDaemon = true) {
        while (!server.isClosed) {
            runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        flush()
                    }
                }
            }
        }
    }

    private fun randomPassword(): CharArray = UUID.randomUUID().toString().toCharArray()

    private fun selfSignedKeyStore(file: File, password: CharArray): KeyStore {
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "2", "-dname", "CN=localhost", "-ext", "san=ip:127.0.0.1",
            "-storetype", "PKCS12", "-keystore", file.absolutePath,
            "-storepass", String(password), "-keypass", String(password)
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password) } }
    }
}
