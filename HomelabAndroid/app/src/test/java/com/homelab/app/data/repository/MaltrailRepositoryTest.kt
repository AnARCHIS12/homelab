package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.MaltrailApi
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SERVER_NONCE = "0123456789abcdef0123456789abcdef"

// Expected proof for admin / s3cret with this salt, 1000 iterations and SERVER_NONCE,
// computed outside the app from the algorithm of Maltrail's core/password.py.
private const val EXPECTED_PROOF = "63877a928fa5869f740136620f9cfeb1da4dc46de614dc59290d5119e9a6f345"
private const val SESSION = "maltrail_sessid=abc123"

class MaltrailRepositoryTest {

    private val requests = mutableListOf<Request>()

    private fun repository(server: (Request) -> Response): MaltrailRepository {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests += chain.request()
                server(chain.request())
            }
            .build()
        val selector = mockk<TlsClientSelector>()
        every { selector.forAllowSelfSigned(any(), any<String>()) } returns client
        return MaltrailRepository(mockk<MaltrailApi>(), selector)
    }

    private fun Request.reply(code: Int, body: String = "", cookie: String? = null): Response {
        val builder = Response.Builder()
            .request(this)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("reply")
            .body(body.toResponseBody())
        cookie?.let { builder.header("Set-Cookie", "$it; path=/; HttpOnly") }
        return builder.build()
    }

    private fun Request.form(): Map<String, String> {
        val form = body as FormBody
        return (0 until form.size).associate { form.name(it) to form.value(it) }
    }

    private fun Request.counts(): Response =
        if (header("Cookie") == SESSION) reply(200, "{}") else reply(401)

    private fun login(repository: MaltrailRepository): String = runBlocking {
        repository.authenticate("https://maltrail.example", "admin", "s3cret")
    }

    @Test
    fun `signs in to Maltrail 3_7 with a proof built on the server's nonce`() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/login/params" -> request.reply(
                    200,
                    """{"salt":"00112233445566778899aabbccddeeff","iterations":1000,"nonce":"$SERVER_NONCE"}"""
                )
                "/login" -> {
                    val form = request.form()
                    val accepted = form["username"] == "admin" &&
                        form["nonce"] == SERVER_NONCE && form["proof"] == EXPECTED_PROOF
                    if (accepted) request.reply(200, "Login success", SESSION) else request.reply(401)
                }
                else -> request.counts()
            }
        }

        assertEquals(SESSION, login(repository))
        assertEquals("admin", requests.first().url.queryParameter("username"))
    }

    @Test
    fun `still signs in to an older Maltrail without the params step`() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/login/params" -> request.reply(401, "Login failed")
                "/login" -> {
                    if (request.form()["hash"].isNullOrEmpty()) request.reply(401)
                    else request.reply(200, "Login success", SESSION)
                }
                else -> request.counts()
            }
        }

        assertEquals(SESSION, login(repository))
    }

    @Test
    fun `a failing server is not mistaken for an older Maltrail`() {
        val repository = repository { request -> request.reply(503) }

        val failure = runCatching { login(repository) }.exceptionOrNull()

        assertTrue(failure?.message.orEmpty().contains("503"))
        assertEquals(listOf("/login/params"), requests.map { it.url.encodedPath })
    }

    @Test
    fun `refuses an absurd iteration count from the server`() {
        val repository = repository { request ->
            request.reply(
                200,
                """{"salt":"00112233445566778899aabbccddeeff","iterations":2000000000,"nonce":"$SERVER_NONCE"}"""
            )
        }

        val failure = runCatching { login(repository) }.exceptionOrNull()

        assertTrue(failure?.message.orEmpty().contains("login parameters"))
        assertEquals(listOf("/login/params"), requests.map { it.url.encodedPath })
    }
}
