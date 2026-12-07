package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request

internal class OciLayerStore(
    private val http: OkHttpClient,
    private val retryPolicy: OciHttpRetryPolicy = OciHttpRetryPolicy(),
) {
    /**
     * 下载单个 OCI layer（带断点续传）：
     * - 已校验完成的缓存直接命中（`sha256-<digest>.layer`）；
     * - 损坏缓存不按文件名 unlink（对齐 proot-distro 5.11.0 `e469bad`），仅在新层校验通过后原子替换；
     * - 中断残留的 `.part` 通过 HTTP `Range: bytes=<已有大小>-` 续传，不必整层重下；
     * - 对齐 5.10.1：429/503 遵守 `Retry-After`，配额耗尽及 401/403 立即失败不重试。
     */
    suspend fun download(
        url: String,
        digest: String,
        token: () -> String,
        cacheDir: File,
        imageRef: String = url,
        endpointHost: String = "",
        hasCredentials: Boolean = false,
        progress: suspend (Long) -> Unit,
    ): File {
        val expected = validateDigest(digest)
        val target = File(cacheDir, "sha256-$expected.layer")
        if (target.isFile && sha256(target) == expected) return target
        cacheDir.mkdirs()
        val partial = File(cacheDir, "sha256-$expected.part")
        var attempt = 0
        while (true) {
            attempt++
            val actual = downloadWithHttpRetries(
                url, expected, token, partial, imageRef, endpointHost, hasCredentials, progress,
            )
            if (actual == expected) {
                atomicReplaceFile(partial, target)
                return target
            }
            partial.delete()
            if (attempt >= MAX_BLOB_DOWNLOAD_ATTEMPTS) {
                check(false) { "OCI layer 摘要校验失败：期望 $expected（已重试 $MAX_BLOB_DOWNLOAD_ATTEMPTS 次）" }
            }
        }
    }

    private suspend fun downloadWithHttpRetries(
        url: String,
        expected: String,
        token: () -> String,
        partial: File,
        imageRef: String,
        endpointHost: String,
        hasCredentials: Boolean,
        progress: suspend (Long) -> Unit,
    ): String {
        val authHeader = formatAuthorizationHeader(token())
        var httpAttempt = 0
        while (true) {
            httpAttempt++
            currentCoroutineContext().ensureActive()
            val existing = if (partial.isFile) partial.length() else 0L
            val md = MessageDigest.getInstance("SHA-256")
            if (existing > 0) {
                partial.inputStream().use { input -> hashInto(md, input) }
            }
            val request = Request.Builder().url(url)
                .header("User-Agent", PROOT_DISTRO_USER_AGENT)
                .apply { authHeader?.let { header("Authorization", it) } }
                .apply { if (existing > 0) header("Range", "bytes=$existing-") }
                .build()
            var retryDelayMs: Long? = null
            try {
                http.newCall(request).execute().use { response ->
                    var append = false
                    var count = existing
                    var actual: String? = null
                    when (val code = response.code) {
                        206 -> append = true
                        200 -> if (existing > 0) {
                            partial.delete()
                            count = 0
                            md.reset()
                        }
                        416 -> actual = if (partial.isFile) sha256(partial) else ""
                        401, 403 -> throw OciRegistryAuthException(
                            retryPolicy.authDeniedMessage(imageRef, code, hasCredentials),
                            code,
                        )
                        else -> {
                            if (retryPolicy.isRetryableStatus(code, response.headers) &&
                                httpAttempt < retryPolicy.maxAttempts
                            ) {
                                retryDelayMs = retryPolicy.retryDelayMillis(code, response.headers)
                            } else if (code == 429) {
                                throw OciRegistryRateLimitException(
                                    retryPolicy.rateLimitedMessage(imageRef, endpointHost, response, hasCredentials),
                                    retryPolicy.parseRetryAfterSeconds(response.headers),
                                )
                            } else {
                                check(false) { "下载 OCI layer 失败 HTTP $code" }
                            }
                        }
                    }
                    if (retryDelayMs == null) {
                        if (actual == null) {
                            response.body.byteStream().use { input ->
                                FileOutputStream(partial, append).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        output.write(buffer, 0, read)
                                        md.update(buffer, 0, read)
                                        count += read
                                        progress(count)
                                    }
                                }
                            }
                            actual = md.digest().joinToString("") { "%02x".format(it) }
                        }
                        return actual
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (!retryPolicy.isRetryableException(io) || httpAttempt >= retryPolicy.maxAttempts) throw io
                retryDelayMs = retryPolicy.retryDelayMillis(500, okhttp3.Headers.headersOf())
            }
            retryDelayMs?.let {
                currentCoroutineContext().ensureActive()
                retryPolicy.sleepSuspend(it)
            }
        }
    }

    private fun formatAuthorizationHeader(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("Bearer ", ignoreCase = true) ||
            trimmed.startsWith("Basic ", ignoreCase = true)
        ) {
            trimmed
        } else {
            "Bearer $trimmed"
        }
    }

    private fun validateDigest(value: String): String {
        if ('\n' in value || '\r' in value) throw SecurityException("非法或不支持的 OCI digest：$value")
        val match = SHA256_DIGEST_RE.matchEntire(value)
            ?: throw SecurityException("非法或不支持的 OCI digest：$value")
        return match.groupValues[1].lowercase()
    }

    internal companion object {
        private const val MAX_BLOB_DOWNLOAD_ATTEMPTS = 2
        private val SHA256_DIGEST_RE = Regex("sha256:([0-9a-fA-F]{64})")
        private val LAYER_FILE_RE = Regex("sha256-([0-9a-f]{64})\\.layer")

        fun verifyCachedLayerFile(file: File): Boolean {
            if (!file.isFile) return false
            val match = LAYER_FILE_RE.matchEntire(file.name) ?: return false
            return runCatching { sha256(file) == match.groupValues[1] }.getOrDefault(false)
        }

        private fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> hashInto(md, input) }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun hashInto(md: MessageDigest, input: InputStream) {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
    }
}
