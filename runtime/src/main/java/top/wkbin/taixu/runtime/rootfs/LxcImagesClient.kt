package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.runtime.DistributionSpec
import top.wkbin.taixu.runtime.DownloadProgress

/**
 * lxc-images rootfs 下载兜底通道（多镜像竞速 + 断点续传 + SHA256SUMS 摘要校验）。
 *
 * 每次拉取前并发探测所有镜像源延迟并按可达性/延迟优选尝试（清华 TUNA、中科大 USTC、北外 BFSU、LXC 官方源），
 * 下载阶段复用 [ResumableFileDownloader] 实现断网/EOF 自动 `Range` 续传与速率/ETA 上报。
 */
class LxcImagesClient private constructor(
    http: OkHttpClient,
    private val logger: AppLogger,
    private val mirrorBases: List<String>,
    retryPolicy: OciHttpRetryPolicy,
    private val racerProbeTimeoutMs: Long,
) {
    constructor(http: OkHttpClient, logger: AppLogger) : this(
        http = http,
        logger = logger,
        mirrorBases = MIRROR_BASES,
        retryPolicy = OciHttpRetryPolicy(),
        racerProbeTimeoutMs = RootfsMirrorRacer.DEFAULT_PROBE_TIMEOUT_MS,
    )

    internal constructor(
        http: OkHttpClient,
        logger: AppLogger,
        mirrorBases: List<String>,
        retryPolicy: OciHttpRetryPolicy = OciHttpRetryPolicy(maxAttempts = 3, baseRetryDelayMillis = 10L),
        racerProbeTimeoutMs: Long = RootfsMirrorRacer.DEFAULT_PROBE_TIMEOUT_MS,
        @Suppress("UNUSED_PARAMETER") forTest: Unit,
    ) : this(http, logger, mirrorBases, retryPolicy, racerProbeTimeoutMs)

    private val http = http.forRootfsDownloads()
    private val racer = RootfsMirrorRacer(this.http, probeTimeoutMs = racerProbeTimeoutMs)
    private val downloader = ResumableFileDownloader(this.http, retryPolicy)

    /** 该发行版是否提供 lxc-images 兜底镜像。 */
    fun supports(distributionId: String): Boolean = lxcPathFor(distributionId) != null

    suspend fun pull(
        distribution: DistributionSpec,
        cacheDir: File,
        onProgress: suspend (DownloadProgress) -> Unit,
        applyLayer: suspend (File, String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val lxcPath = lxcPathFor(distribution.id)
            ?: error("lxc-images 暂不支持发行版 ${distribution.id}")
        cacheDir.mkdirs()
        val ranked = racer.rank(
            mirrorBases.map { base ->
                MirrorCandidate(id = base, probeUrl = "$base/$lxcPath/arm64/default/", payload = base)
            },
        )
        var lastFailure: Throwable? = null
        for (mirror in ranked) {
            val base = mirror.candidate.payload
            try {
                val buildDir = resolveLatestBuild(base, lxcPath)
                val expectedSha = fetchExpectedSha256(base, lxcPath, buildDir)
                val target = File(cacheDir, "sha256-$expectedSha.rootfs.tar.xz")
                val url = buildUrl(base, lxcPath, buildDir, "rootfs.tar.xz")
                val label = "lxc-images(${urlHost(base)})"
                val blob = downloader.download(url, target, expectedSha, label, onProgress)
                applyLayer(blob, MEDIA_TYPE_ROOTFS_TAR_XZ)
                return@withContext "lxc-$PROOT_DISTRO_VERSION-${distribution.id}-$buildDir"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                lastFailure = failure
                logger.w("lxc-images 镜像源 $base 不可用（${distribution.id}）", failure)
            }
        }
        throw lastFailure ?: IllegalStateException("没有可用的 lxc-images 镜像源")
    }

    /** 抓取目录列表并解析出最新一次构建的时间戳目录（形如 20260820_05:24）。 */
    private fun resolveLatestBuild(mirrorBase: String, lxcPath: String): String {
        val url = "$mirrorBase/$lxcPath/arm64/default/"
        val body = fetchText(url, metadataClient())
        val builds = Regex("(\\d{8}_\\d{2}(?:%3A|:)\\d{2})/")
            .findAll(body)
            .map { it.groupValues[1].replace("%3A", ":") }
            .distinct()
            .sorted()
            .toList()
        check(builds.isNotEmpty()) { "lxc-images 目录解析失败：$url" }
        return builds.last()
    }

    /** 读取构建目录中的 SHA256SUMS，取 rootfs.tar.xz 的摘要。 */
    private fun fetchExpectedSha256(mirrorBase: String, lxcPath: String, buildDir: String): String {
        val url = buildUrl(mirrorBase, lxcPath, buildDir, "SHA256SUMS")
        val body = fetchText(url, metadataClient())
        val expected = body.lineSequence()
            .firstOrNull { it.trimEnd().endsWith("rootfs.tar.xz") }
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.firstOrNull()
            ?.lowercase()
            ?: error("SHA256SUMS 中找不到 rootfs.tar.xz 条目：$url")
        check(expected.matches(Regex("[0-9a-f]{64}"))) { "lxc-images SHA256SUMS 摘要格式非法：$expected" }
        return expected
    }

    /** 时间戳目录名中的冒号需要编码，避免部分 HTTP 栈拒绝路径。 */
    private fun buildUrl(mirrorBase: String, lxcPath: String, buildDir: String, fileName: String): String =
        "$mirrorBase/$lxcPath/arm64/default/${buildDir.replace(":", "%3A")}/$fileName"

    private fun urlHost(baseUrl: String): String =
        baseUrl.substringAfter("://").substringBefore('/').ifBlank { baseUrl }

    private fun fetchText(url: String, client: OkHttpClient): String {
        val request = Request.Builder().url(url).header("User-Agent", PROOT_DISTRO_USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "lxc-images 元数据请求失败 HTTP ${response.code}: $url" }
            return readMetadataBody(response.body, url).toString(Charsets.UTF_8)
        }
    }

    /** 元数据请求（目录列表 / SHA256SUMS）使用短超时，避免兜底线路拖慢整体安装。 */
    private fun metadataClient(): OkHttpClient = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private companion object {
        /** 镜像源候选集合：并发测速后优选延迟最低的可达节点，官方源兜底。 */
        val MIRROR_BASES = listOf(
            "https://mirrors.tuna.tsinghua.edu.cn/lxc-images/images",
            "https://mirrors.ustc.edu.cn/lxc-images/images",
            "https://mirrors.bfsu.edu.cn/lxc-images/images",
            "https://images.linuxcontainers.org/images",
        )
        const val MEDIA_TYPE_ROOTFS_TAR_XZ = "application/x-tar.xz"

        /**
         * 发行版 id → lxc-images 路径映射。
         * 注意：lxc-images 只有 default（极简）rootfs，不含 buildpack-deps 工具链，
         * 因此仅作为兜底线路，不能等价替换 OCI 镜像。
         */
        fun lxcPathFor(distributionId: String): String? = when (distributionId.lowercase()) {
            "debian" -> "debian/bookworm"
            "ubuntu" -> "ubuntu/noble"
            "kali" -> "kali/current"
            "arch" -> "archlinux/current"
            else -> null
        }
    }
}
