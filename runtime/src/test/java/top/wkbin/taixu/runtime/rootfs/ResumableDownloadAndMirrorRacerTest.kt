package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.runtime.DistributionSpec
import top.wkbin.taixu.runtime.DownloadProgress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResumableDownloadAndMirrorRacerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `mirror racer prioritizes healthy lowest latency mirror including OCI 401 and keeps fallback`() = runBlocking {
        val slowServer = MockWebServer()
        val fastServer = MockWebServer()
        val deadServer = MockWebServer()
        slowServer.start()
        fastServer.start()
        deadServer.start()
        try {
            slowServer.enqueue(MockResponse().setHeadersDelay(350, TimeUnit.MILLISECONDS).setResponseCode(200))
            // OCI /v2/ ping returns 401 WWW-Authenticate when healthy
            fastServer.enqueue(MockResponse().setResponseCode(401))
            deadServer.enqueue(MockResponse().setResponseCode(503))

            val racer = RootfsMirrorRacer(OkHttpClient(), probeTimeoutMs = 2_000L)
            val ranked = racer.rank(
                listOf(
                    MirrorCandidate("dead", deadServer.url("/v2/").toString(), "dead"),
                    MirrorCandidate("slow", slowServer.url("/v2/").toString(), "slow"),
                    MirrorCandidate("fast", fastServer.url("/v2/").toString(), "fast"),
                ),
            )
            assertEquals(listOf("fast", "slow", "dead"), ranked.map { it.candidate.id })
            assertTrue(ranked[0].reachable)
            assertTrue(ranked[1].reachable)
            assertTrue(!ranked[2].reachable)
        } finally {
            slowServer.shutdown()
            fastServer.shutdown()
            deadServer.shutdown()
        }
    }

    @Test
    fun `resumable downloader recovers from partial file and transient 503 with SHA256 verification`() = runBlocking {
        val payload = ByteArray(128 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val expectedSha = sha256Hex(payload)
        val splitPoint = 40 * 1024
        val server = MockWebServer()
        server.start()
        try {
            val requests = mutableListOf<String?>()
            server.dispatcher = object : Dispatcher() {
                private var callCount = 0
                override fun dispatch(request: RecordedRequest): MockResponse {
                    callCount++
                    val range = request.getHeader("Range")
                    requests += range
                    return if (callCount == 1) {
                        MockResponse().setResponseCode(503).setHeader("Retry-After", "0")
                    } else if (range == "bytes=$splitPoint-") {
                        val rest = payload.copyOfRange(splitPoint, payload.size)
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Length", rest.size.toString())
                            .setHeader("Content-Range", "bytes $splitPoint-${payload.size - 1}/${payload.size}")
                            .setBody(Buffer().write(rest))
                    } else {
                        MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                    }
                }
            }

            val cacheDir = tempFolder.newFolder("cache")
            val target = File(cacheDir, "rootfs.tar.xz")
            val part = File(cacheDir, "rootfs.tar.xz.part")
            part.writeBytes(payload.copyOfRange(0, splitPoint))

            val progresses = mutableListOf<DownloadProgress>()
            val downloader = ResumableFileDownloader(
                http = OkHttpClient(),
                retryPolicy = OciHttpRetryPolicy(
                    maxAttempts = 3,
                    baseRetryDelayMillis = 10L,
                    sleepSuspend = { _ -> },
                ),
            )
            val result = downloader.download(
                url = server.url("/rootfs.tar.xz").toString(),
                target = target,
                expectedSha256 = expectedSha,
                sourceLabel = "test-mirror",
                onProgress = { progresses += it },
            )

            assertEquals(expectedSha, sha256Hex(result.readBytes()))
            assertEquals(listOf("bytes=$splitPoint-", "bytes=$splitPoint-"), requests)
            assertTrue(progresses.any { it.resumedBytes == splitPoint.toLong() && it.activeSource == "test-mirror" })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `resumable downloader replaces corrupt partial archive via checksum retry`() = runBlocking {
        val payload = "verified-rootfs-archive-bytes".repeat(500).toByteArray()
        val expectedSha = sha256Hex(payload)
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(206).setBody("corrupt-tail"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

            val dir = tempFolder.newFolder("corrupt_part")
            val target = File(dir, "blob.tar.xz")
            File(dir, "blob.tar.xz.part").writeBytes(ByteArray(100) { 0x55 })

            val downloader = ResumableFileDownloader(
                http = OkHttpClient(),
                retryPolicy = OciHttpRetryPolicy(maxAttempts = 2, baseRetryDelayMillis = 5L, sleepSuspend = {}),
            )
            val result = downloader.download(
                url = server.url("/blob.tar.xz").toString(),
                target = target,
                expectedSha256 = expectedSha,
                sourceLabel = "mirror-a",
                onProgress = {},
            )
            assertEquals(expectedSha, sha256Hex(result.readBytes()))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `lxc client selects fast healthy mirror via racer and verifies SHA256SUMS`() = runBlocking {
        val payload = ByteArray(4096) { (it and 0x7F).toByte() }
        val expectedSha = sha256Hex(payload)
        val badMirror = MockWebServer()
        val goodMirror = MockWebServer()
        badMirror.start()
        goodMirror.start()
        try {
            badMirror.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(500)
            }
            goodMirror.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        request.method == "HEAD" -> MockResponse().setResponseCode(200)
                        path.endsWith("/ubuntu/noble/arm64/default/") ->
                            MockResponse().setResponseCode(200).setBody("<a href=\"20261209_10:00/\">20261209_10:00/</a>")
                        path.endsWith("/SHA256SUMS") ->
                            MockResponse().setResponseCode(200).setBody("$expectedSha  rootfs.tar.xz\n")
                        path.endsWith("/rootfs.tar.xz") ->
                            MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            val context = RuntimeEnvironment.getApplication()
            val client = LxcImagesClient(
                http = OkHttpClient(),
                logger = AppLogger(context, SensitiveDataRedactor { it }),
                mirrorBases = listOf(badMirror.url("/images").toString(), goodMirror.url("/images").toString()),
                racerProbeTimeoutMs = 1_500L,
                forTest = Unit,
            )
            val distro = DistributionSpec(
                id = "ubuntu",
                displayName = "Ubuntu",
                version = "24.04",
                imageReference = "docker.io/library/ubuntu:24.04",
            )
            var appliedFile: File? = null
            val progresses = mutableListOf<DownloadProgress>()
            val version = client.pull(
                distribution = distro,
                cacheDir = tempFolder.newFolder("lxc_cache"),
                onProgress = { progresses += it },
                applyLayer = { file, _ -> appliedFile = file },
            )
            assertTrue(version.contains("20261209_10:00"))
            assertEquals(expectedSha, sha256Hex(appliedFile!!.readBytes()))
            assertTrue(progresses.any { it.activeSource?.startsWith("lxc-images(") == true })
        } finally {
            badMirror.shutdown()
            goodMirror.shutdown()
        }
    }

    @Test
    fun `download progress formats speed eta source and resumed megabytes`() {
        val progress = DownloadProgress(
            downloadedBytes = 25L * 1024L * 1024L,
            totalBytes = 100L * 1024L * 1024L,
            bytesPerSecond = 2_621_440L, // 2.5 MB/s
            etaSeconds = 30L,
            activeSource = "DaoCloud public mirror",
            resumedBytes = 10L * 1024L * 1024L,
        )
        val detail = progress.formatDetail()
        assertTrue(detail.contains("25 / 100 MB"))
        assertTrue(detail.contains("2.5 MB/s"))
        assertTrue(detail.contains("剩余 30s"))
        assertTrue(detail.contains("DaoCloud public mirror"))
        assertTrue(detail.contains("已续传 10 MB"))
    }
}
