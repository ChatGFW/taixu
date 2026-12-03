package top.wkbin.taixu.core.network

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkChangeCallAborterTest {
    @Test
    fun `initial network registration keeps call alive while network switch aborts stalled external call`() {
        val acceptedLatch = CountDownLatch(1)
        val releaseSocketLatch = CountDownLatch(1)
        val server = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        val serverThread = thread(name = "stalled-llm-server", isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    acceptedLatch.countDown()
                    releaseSocketLatch.await(5, TimeUnit.SECONDS)
                    socket.close()
                }
            }
        }

        try {
            val tracker = InFlightLlmCallTracker()
            val client = OkHttpClient.Builder()
                .addInterceptor(NetworkChangeAbortInterceptor(tracker))
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            // Use nip.io / non-loopback hostname resolved via custom DNS to local test socket so tracker treats it as external.
            val dnsClient = client.newBuilder()
                .dns { hostname ->
                    if (hostname == "api.mock-llm.example") {
                        listOf(InetAddress.getByName("127.0.0.1"))
                    } else {
                        okhttp3.Dns.SYSTEM.lookup(hostname)
                    }
                }
                .build()

            var caught: Throwable? = null
            val callThread = thread(name = "external-llm-caller") {
                try {
                    dnsClient.newCall(
                        Request.Builder()
                            .url("http://api.mock-llm.example:${server.localPort}/v1/chat/completions")
                            .build(),
                    ).execute().close()
                } catch (t: Throwable) {
                    caught = t
                }
            }

            assertTrue("Call should connect to test socket", acceptedLatch.await(3, TimeUnit.SECONDS))
            assertEquals(1, tracker.activeCount())

            // Initial default network callback must NOT cancel active calls.
            assertEquals(0, tracker.onNetworkAvailable("wifi-net-100"))
            assertEquals(1, tracker.activeCount())

            // Switching to cellular network must cancel immediately and surface NetworkSwitchedIOException.
            assertEquals(1, tracker.onNetworkAvailable("cell-net-200"))
            callThread.join(3_000)
            assertTrue("Expected NetworkSwitchedIOException, got $caught", caught is NetworkSwitchedIOException)
            assertEquals(0, tracker.activeCount())
        } finally {
            releaseSocketLatch.countDown()
            runCatching { server.close() }
            serverThread.join(1_000)
        }
    }

    @Test
    fun `loopback hosts are exempt from network switch cancellation`() {
        val tracker = InFlightLlmCallTracker()
        assertTrue(tracker.isExemptHost("127.0.0.1"))
        assertTrue(tracker.isExemptHost("localhost"))
        assertTrue(tracker.isExemptHost("::1"))
        assertTrue(!tracker.isExemptHost("api.openai.com"))
    }
}
