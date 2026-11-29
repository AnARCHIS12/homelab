package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.DockhandApi
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DockhandRepositoryTest {

    // Strict mock: any call to images, volumes, networks or activity fails the test.
    private val api = mockk<DockhandApi>()
    private val repository = DockhandRepository(api, mockk<TlsClientSelector>(), mockk(relaxed = true))

    @Test
    fun `counts containers of every environment without loading the dashboard`() = runBlocking {
        givenEnvironments(1, 2)
        givenContainers("1", """[{"id":"a","name":"web","state":"running"},{"id":"b","name":"job","state":"exited"}]""")
        givenContainers("2", """[{"id":"c","name":"db","state":"running"}]""")

        val containers = repository.getAllContainers("dockhand")

        assertEquals(3, containers.size)
        assertEquals(2, containers.count { it.isRunning })
    }

    @Test
    fun `an unreachable environment does not hide the others`() = runBlocking {
        givenEnvironments(1, 2)
        givenContainers("1", """[{"id":"a","name":"web","state":"running"}]""")
        coEvery { api.getContainers(any(), "dockhand", "2") } throws IOException("offline")

        assertEquals(1, repository.getAllContainers("dockhand").size)
    }

    @Test
    fun `fails when every environment fails instead of showing zero`() {
        givenEnvironments(1)
        coEvery { api.getContainers(any(), "dockhand", "1") } throws IOException("offline")

        assertThrows(IOException::class.java) {
            runBlocking { repository.getAllContainers("dockhand") }
        }
    }

    private fun givenEnvironments(vararg ids: Int) {
        val body = ids.joinToString(prefix = "[", postfix = "]") { """{"id":$it,"name":"env$it"}""" }
        coEvery { api.getEnvironments(any(), "dockhand") } returns json(body)
    }

    private fun givenContainers(env: String, body: String) {
        coEvery { api.getContainers(any(), "dockhand", env) } returns json(body)
    }

    private fun json(body: String): JsonElement = Json.parseToJsonElement(body)
}
