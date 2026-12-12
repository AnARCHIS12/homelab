package com.homelab.app.data.remote

import com.homelab.app.data.repository.ServiceInstancesRepository
import com.homelab.app.domain.model.ServiceInstance
import com.homelab.app.util.ServiceType
import io.mockk.mockk
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertTrue
import org.junit.Test

class CleartextBlockedTest {

    @Test
    fun `blocked HTTP fails the call without sending anything or crashing`() {
        ServerSocket(0).use { server ->
            server.soTimeout = 500
            val url = "http://127.0.0.1:${server.localPort}/"
            val selector = TlsClientSelector(mockk<ServiceInstancesRepository>(), OkHttpClient())
            val instance = ServiceInstance(id = "id", type = ServiceType.BESZEL, label = "Beszel", url = url)
            val done = CountDownLatch(1)
            var failure: IOException? = null

            selector.clientForInstance(instance).newCall(Request.Builder().url(url).build())
                .enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        failure = e
                        done.countDown()
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.close()
                        done.countDown()
                    }
                })

            assertTrue(done.await(5, TimeUnit.SECONDS))
            // The typed exception, not OkHttp's "canceled due to" wrapper that precedes a crash.
            assertTrue(failure is CleartextBlockedException)
            assertTrue(runCatching { server.accept() }.isFailure)
        }
    }
}
