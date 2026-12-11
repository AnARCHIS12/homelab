package com.homelab.app.data.repository

import android.net.Uri
import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.DockmonApi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Response

class DockmonRepositoryTest {

    private val api = mockk<DockmonApi>()
    private val repository = DockmonRepository(api, mockk<TlsClientSelector>())

    // android.net.Uri is a stub on the JVM: identifiers used here need no escaping.
    @Before
    fun stubUriEncoding() {
        mockkStatic(Uri::class)
        every { Uri.encode(any()) } answers { firstArg() }
    }

    @After
    fun restoreUri() {
        unmockkStatic(Uri::class)
    }

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun `reads log lines from DockMon's JSON answer`() = runBlocking {
        coEvery { api.getContainerLogs("host-1", "abc123", any(), "dockmon", 200) } returns json(
            """{"container_id":"abc123","logs":[{"timestamp":"t1","log":"started"},{"timestamp":"t2","log":"ready"}]}"""
        )

        assertEquals("started\nready", repository.getContainerLogs("dockmon", "host-1", "abc123"))
    }

    @Test
    fun `restarts the container under its host`() = runBlocking {
        coEvery { api.restartContainer("host-1", "abc123", any(), any(), "dockmon") } returns
            Response.success(json("""{"status":"success"}"""))

        val result = repository.restartContainer("dockmon", "host-1", "abc123")

        assertTrue(result.success)
        coVerify { api.restartContainer("host-1", "abc123", any(), any(), "dockmon") }
    }

    @Test
    fun `a failed restart is reported as failed`() = runBlocking {
        coEvery { api.restartContainer(any(), any(), any(), any(), any()) } returns
            Response.success(json("""{"status":"failed"}"""))

        assertFalse(repository.restartContainer("dockmon", "host-1", "abc123").success)
    }

    @Test
    fun `a blocked update gives DockMon's reason`() = runBlocking {
        coEvery { api.updateContainer("host-1", "abc123", any(), any(), "dockmon") } returns
            Response.success(json("""{"status":"blocked","validation":"block","reason":"Pinned by policy"}"""))

        val result = repository.updateContainer("dockmon", "host-1", "abc123")

        assertFalse(result.success)
        assertEquals("Pinned by policy", result.message)
    }

    @Test
    fun `a successful update gives DockMon's message`() = runBlocking {
        coEvery { api.updateContainer(any(), any(), any(), any(), any()) } returns
            Response.success(json("""{"status":"success","message":"Container successfully updated to nginx:1.27"}"""))

        val result = repository.updateContainer("dockmon", "host-1", "abc123")

        assertTrue(result.success)
        assertEquals("Container successfully updated to nginx:1.27", result.message)
    }
}
