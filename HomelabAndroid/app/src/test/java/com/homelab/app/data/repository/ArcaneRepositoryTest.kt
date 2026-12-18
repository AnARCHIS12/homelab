package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.ArcaneApi
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class ArcaneRepositoryTest {

    private val api = mockk<ArcaneApi>()
    private val tlsClientSelector = mockk<TlsClientSelector>(relaxed = true)
    private val repository = ArcaneRepository(api, tlsClientSelector)

    @Test
    fun `getDashboard parses v3 agents containers and projects`() = runTest {
        coEvery { api.getAgents(instanceId = "inst-1") } returns Json.parseToJsonElement(
            """
            {
              "data": [
                {"id": "0", "name": "local", "status": "online", "enabled": true, "connected": true}
              ]
            }
            """.trimIndent()
        )
        coEvery { api.getAgentContainers(instanceId = "inst-1", envId = "0") } returns Json.parseToJsonElement(
            """
            {
              "data": [
                {
                  "id": "c1",
                  "names": ["/caddy"],
                  "image": "caddy:2",
                  "state": "running",
                  "status": "Up 3 hours",
                  "ports": [{"publicPort": 443, "privatePort": 443}],
                  "updateInfo": {"hasUpdate": true}
                },
                {
                  "id": "c2",
                  "names": ["/backup"],
                  "image": "alpine:latest",
                  "state": "exited",
                  "status": "Exited (0)"
                }
              ],
              "counts": {"runningContainers": 1, "totalContainers": 2}
            }
            """.trimIndent()
        )
        coEvery { api.getAgentProjects(instanceId = "inst-1", envId = "0") } returns Json.parseToJsonElement(
            """
            {
              "data": [
                {"id": "p1", "name": "media", "status": "running", "runningCount": 3, "serviceCount": 3, "isArchived": false},
                {"id": "p2", "name": "old", "status": "stopped", "runningCount": 0, "serviceCount": 1, "isArchived": true}
              ]
            }
            """.trimIndent()
        )

        val dashboard = repository.getDashboard("inst-1")
        assertEquals("0", dashboard.selectedEnvironmentId)
        assertEquals(1, dashboard.runningContainers)
        assertEquals(1, dashboard.stoppedContainers)
        assertEquals(2, dashboard.containers.size)
        assertEquals("caddy", dashboard.containers[0].name)
        assertTrue(dashboard.containers[0].hasUpdate)
        assertEquals("443:443", dashboard.containers[0].portsSummary)
        assertFalse(dashboard.containers[1].isRunning)
        assertEquals(1, dashboard.projects.size)
        assertEquals("media", dashboard.projects[0].name)
    }

    @Test
    fun `getSummary falls back to v2 environments endpoint on 404`() = runTest {
        val notFound = HttpException(
            Response.error<String>(404, "Not Found".toResponseBody("text/plain".toMediaType()))
        )
        coEvery { api.getAgents(instanceId = "inst-1") } throws notFound
        coEvery { api.getEnvironments(instanceId = "inst-1") } returns Json.parseToJsonElement(
            """{"data": [{"id": "0", "name": "local", "status": "online"}]}"""
        )
        coEvery { api.getAgentContainers(instanceId = "inst-1", envId = "0") } throws notFound
        coEvery { api.getEnvironmentContainers(instanceId = "inst-1", envId = "0") } returns Json.parseToJsonElement(
            """{"data": [], "counts": {"running": 4, "total": 5}}"""
        )

        val summary = repository.getSummary("inst-1")
        assertEquals(4, summary.runningContainers)
        assertEquals(5, summary.totalContainers)
        assertEquals(1, summary.environmentCount)
    }

    @Test
    fun `getSummary aggregates containers across all environments`() = runTest {
        coEvery { api.getAgents(instanceId = "inst-1") } returns Json.parseToJsonElement(
            """
            {
              "data": [
                {"id": "0", "name": "local", "status": "online", "enabled": true, "connected": true},
                {"id": "env-2", "name": "nas", "status": "online", "enabled": true, "connected": true},
                {"id": "env-3", "name": "offline-node", "status": "offline", "enabled": true, "connected": false}
              ]
            }
            """.trimIndent()
        )
        coEvery { api.getAgentContainers(instanceId = "inst-1", envId = "0") } returns Json.parseToJsonElement(
            """{"data": [], "counts": {"runningContainers": 3, "totalContainers": 5}}"""
        )
        coEvery { api.getAgentContainers(instanceId = "inst-1", envId = "env-2") } returns Json.parseToJsonElement(
            """{"data": [], "counts": {"runningContainers": 7, "totalContainers": 8}}"""
        )
        coEvery { api.getAgentContainers(instanceId = "inst-1", envId = "env-3") } throws RuntimeException("offline")

        val summary = repository.getSummary("inst-1")
        assertEquals(10, summary.runningContainers)
        assertEquals(13, summary.totalContainers)
        assertEquals(3, summary.environmentCount)
    }
}
