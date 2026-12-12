package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.MaltrailApi
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaltrailRepositoryTest {

    private val api = mockk<MaltrailApi>()
    private val tlsClientSelector = mockk<TlsClientSelector>(relaxed = true)
    private val repository = MaltrailRepository(api, tlsClientSelector)

    @Test
    fun `parseSensors parses active, stale, skewed, write and alert fields`() {
        val json = Json.parseToJsonElement(
            """
            {
              "now": 1765540000,
              "sensors": [
                {
                  "sensor": "edge-gw",
                  "version": "3.7.0",
                  "uptime": 86400,
                  "address": "10.0.0.10",
                  "last_seen": 1765539900,
                  "sent": 120,
                  "lost": 0,
                  "captured": 5000,
                  "dropped": 2
                },
                {
                  "sensor": "branch-nas",
                  "version": "3.7.0",
                  "uptime": 1200,
                  "address": "10.0.0.20",
                  "last_seen": 1765538000,
                  "sent": 10,
                  "lost": 3,
                  "captured": 400,
                  "dropped": 1
                }
              ],
              "rejected": ["rogue-node"],
              "write": {
                "dropped": 4,
                "last_error": "disk full",
                "last_failed": 1765539500,
                "failing": true
              },
              "stale_after": 900,
              "skewed": ["branch-nas"],
              "alert": {
                "sent": 12,
                "dropped": 1,
                "failures": 2,
                "last_error": "smtp timeout",
                "last_sent": 1765539800,
                "queued": 3
              }
            }
            """.trimIndent()
        )

        val overview = repository.parseSensors(json)
        assertNotNull(overview)
        overview!!
        assertEquals(2, overview.sensors.size)
        assertEquals(1, overview.activeCount)
        assertEquals(1, overview.staleCount)
        assertTrue(overview.hasServerIssues)

        val activeSensor = overview.sensors[0]
        assertEquals("edge-gw", activeSensor.name)
        assertEquals("3.7.0", activeSensor.version)
        assertFalse(activeSensor.isStale)
        assertFalse(activeSensor.isSkewed)
        assertEquals(5000L, activeSensor.captured)

        val staleSensor = overview.sensors[1]
        assertEquals("branch-nas", staleSensor.name)
        assertTrue(staleSensor.isStale)
        assertTrue(staleSensor.isSkewed)

        assertEquals(listOf("rogue-node"), overview.rejected)
        assertEquals(true, overview.write?.failing)
        assertEquals("disk full", overview.write?.lastError)
        assertEquals(2L, overview.alert?.failures)
        assertEquals(3L, overview.alert?.queued)
    }

    @Test
    fun `getDashboard keeps working when sensors endpoint fails on older Maltrail`() = runTest {
        coEvery { api.getCounts(instanceId = "inst-1") } returns Json.parseToJsonElement(
            """{"1765497600": 5}"""
        )
        coEvery { api.getEvents(instanceId = "inst-1", date = any()) } returns
            "".toResponseBody("text/plain".toMediaType())
        coEvery { api.getSensors(instanceId = "inst-1") } throws IllegalStateException("HTTP 404")

        val dashboard = repository.getDashboard("inst-1")
        assertEquals(1, dashboard.counts.size)
        assertNull(dashboard.sensorsOverview)
    }
}
