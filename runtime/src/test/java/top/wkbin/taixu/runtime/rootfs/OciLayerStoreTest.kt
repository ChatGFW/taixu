package top.wkbin.taixu.runtime.rootfs

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OciLayerStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun compressedLayerDigestMatchesWireBytesAndCacheWorksOffline() = runBlocking {
        MockWebServer().use { server ->
            val bytes = ByteArrayOutputStream().apply {
                GZIPOutputStream(this).use { it.write("rootfs tar contents".toByteArray()) }
            }.toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val url = server.url("/layer").toString()
            val store = OciLayerStore(OkHttpClient().forRootfsDownloads())
            val file = store.download(url, digest, { "" }, cache) {}
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(1, server.requestCount)
            server.shutdown()
            assertEquals(file, store.download(url, digest, { error("Offline authentication") }, cache) {})
        }
    }

    @Test fun rangeResumeHashesPartialAndRemainingBytesTogether() = runBlocking {
        MockWebServer().use { server ->
            val bytes = "complete-layer".toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            File(cache, "sha256-${digest.substringAfter(':')}.part").writeBytes(bytes.copyOfRange(0, 5))
            server.enqueue(MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 5-${bytes.lastIndex}/${bytes.size}")
                .setBody(Buffer().write(bytes.copyOfRange(5, bytes.size))))
            val file = OciLayerStore(OkHttpClient()).download(server.url("/layer").toString(), digest, { "" }, cache) {}
            assertArrayEquals(bytes, file.readBytes())
            assertEquals("bytes=5-", server.takeRequest().getHeader("Range"))
        }
    }

    @Test fun ignoredRangeReplacesPartialRatherThanAppending() = runBlocking {
        MockWebServer().use { server ->
            val bytes = "complete-layer".toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            File(cache, "sha256-${digest.substringAfter(':')}.part").writeText("bad-prefix")
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val file = OciLayerStore(OkHttpClient()).download(server.url("/layer").toString(), digest, { "" }, cache) {}
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun completedPartialWith416IsVerifiedAndCommitted() = runBlocking {
        MockWebServer().use { server ->
            val bytes = "complete-layer".toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            File(cache, "sha256-${digest.substringAfter(':')}.part").writeBytes(bytes)
            server.enqueue(MockResponse().setResponseCode(416))
            val file = OciLayerStore(OkHttpClient()).download(server.url("/layer").toString(), digest, { "" }, cache) {}
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun corruptCacheAndBadDownloadAreReplacedOnlyAfterVerification() = runBlocking {
        MockWebServer().use { server ->
            val bytes = "verified-layer".toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            val target = File(cache, "sha256-${digest.substringAfter(':')}.layer").apply { writeText("bad-cache") }
            server.enqueue(MockResponse().setBody("bad-download"))
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val file = OciLayerStore(OkHttpClient()).download(server.url("/layer").toString(), digest, { "" }, cache) {}
            assertEquals(target, file)
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(2, server.requestCount)
            assertNull(server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    @Test fun persistentDigestMismatchNeverCommitsLayer() {
        MockWebServer().use { server ->
            val digest = digest("expected".toByteArray())
            val cache = temporary.newFolder()
            repeat(2) { server.enqueue(MockResponse().setBody("wrong")) }
            assertThrows(IllegalStateException::class.java) {
                runBlocking { OciLayerStore(OkHttpClient()).download(server.url("/layer").toString(), digest, { "" }, cache) {} }
            }
            assertFalse(File(cache, "sha256-${digest.substringAfter(':')}.layer").exists())
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun corruptLayerCacheIsNotUnlinkedWhenDownloadFails() = runBlocking {
        MockWebServer().use { server ->
            val bytes = "verified-layer".toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            val target = File(cache, "sha256-${digest.substringAfter(':')}.layer").apply { writeText("corrupt-blob") }
            server.enqueue(MockResponse().setResponseCode(404))
            val store = OciLayerStore(OkHttpClient(), OciHttpRetryPolicy(maxAttempts = 1))
            try {
                store.download(server.url("/layer").toString(), digest, { "" }, cache) {}
                fail("Expected failure on 404")
            } catch (_: IllegalStateException) {
            }
            assertTrue("Corrupt cache should not be unlinked on failed download", target.isFile)
            assertEquals("corrupt-blob", target.readText())
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val downloaded = store.download(server.url("/layer").toString(), digest, { "" }, cache) {}
            assertEquals(target, downloaded)
            assertArrayEquals(bytes, target.readBytes())
        }
    }

    @Test fun rateLimitedSpentQuotaFailsFastWithoutRetry() {
        MockWebServer().use { server ->
            val digest = digest("layer".toByteArray())
            val cache = temporary.newFolder()
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .setHeader("RateLimit-Remaining", "0;w=3600"),
            )
            val sleeps = mutableListOf<Long>()
            val policy = OciHttpRetryPolicy(maxAttempts = 5, sleepSuspend = { sleeps.add(it) })
            val err = assertThrows(OciRegistryRateLimitException::class.java) {
                runBlocking {
                    OciLayerStore(OkHttpClient(), policy).download(
                        server.url("/layer").toString(),
                        digest,
                        { "" },
                        cache,
                        imageRef = "ubuntu:24.04",
                        endpointHost = "docker.io",
                    ) {}
                }
            }
            assertEquals(1, server.requestCount)
            assertTrue(sleeps.isEmpty())
            assertTrue(err.message!!.contains("Docker Hub"))
        }
    }

    @Test fun rateLimitedWithShortRetryAfterRetriesAndSucceeds() = runBlocking {
        MockWebServer().use { server ->
            val bytes = "retried-layer".toByteArray()
            val digest = digest(bytes)
            val cache = temporary.newFolder()
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "2"))
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val sleeps = mutableListOf<Long>()
            val policy = OciHttpRetryPolicy(maxAttempts = 3, baseRetryDelayMillis = 1_000L, sleepSuspend = { sleeps.add(it) })
            val file = OciLayerStore(OkHttpClient(), policy).download(server.url("/layer").toString(), digest, { "" }, cache) {}
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(2, server.requestCount)
            assertEquals(listOf(2_000L), sleeps)
        }
    }

    @Test fun rateLimitedLongRetryAfterFailsFastWithoutRetry() {
        MockWebServer().use { server ->
            val digest = digest("layer".toByteArray())
            val cache = temporary.newFolder()
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
            val sleeps = mutableListOf<Long>()
            val policy = OciHttpRetryPolicy(maxAttempts = 3, sleepSuspend = { sleeps.add(it) })
            val err = assertThrows(OciRegistryRateLimitException::class.java) {
                runBlocking {
                    OciLayerStore(OkHttpClient(), policy).download(
                        server.url("/layer").toString(),
                        digest,
                        { "" },
                        cache,
                        imageRef = "n8nio/n8n:latest",
                        endpointHost = "docker.io",
                    ) {}
                }
            }
            assertEquals(1, server.requestCount)
            assertTrue(sleeps.isEmpty())
            assertTrue(err.message!!.contains("2 分钟"))
        }
    }

    @Test fun rateLimitedRelayReportsDockerHubWorkaround() {
        MockWebServer().use { server ->
            val digest = digest("layer".toByteArray())
            val cache = temporary.newFolder()
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .setHeader("RateLimit-Remaining", "0;w=3600")
                    .setHeader("Docker-RateLimit-Source", "1.2.3.4"),
            )
            val policy = OciHttpRetryPolicy(maxAttempts = 3, sleepSuspend = {})
            val err = assertThrows(OciRegistryRateLimitException::class.java) {
                runBlocking {
                    OciLayerStore(OkHttpClient(), policy).download(
                        server.url("/layer").toString(),
                        digest,
                        { "" },
                        cache,
                        imageRef = "n8nio/n8n:latest",
                        endpointHost = server.hostName,
                    ) {}
                }
            }
            assertTrue(err.message!!.contains("中继至 Docker Hub"))
            assertTrue(err.message!!.contains("官方 Docker Hub"))
        }
    }

    @Test fun unauthorizedLayerFailsFastWithoutRetry() {
        MockWebServer().use { server ->
            val digest = digest("layer".toByteArray())
            val cache = temporary.newFolder()
            server.enqueue(MockResponse().setResponseCode(401))
            val sleeps = mutableListOf<Long>()
            val policy = OciHttpRetryPolicy(maxAttempts = 3, sleepSuspend = { sleeps.add(it) })
            assertThrows(OciRegistryAuthException::class.java) {
                runBlocking {
                    OciLayerStore(OkHttpClient(), policy).download(server.url("/layer").toString(), digest, { "" }, cache) {}
                }
            }
            assertEquals(1, server.requestCount)
            assertTrue(sleeps.isEmpty())
        }
    }

    private fun digest(bytes: ByteArray) = "sha256:" + MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
