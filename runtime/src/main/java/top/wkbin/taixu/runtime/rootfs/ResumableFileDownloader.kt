package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import top.wkbin.taixu.runtime.DownloadProgress

/**
 * 抗弱网断点续传文件下载器：
 * - 命中已校验的缓存文件直接返回；
 * - 中断残留 `.part` 文件使用 `Range: bytes=<offset>-` 续传，服务器返回 `206` 时增量哈希后直接追加；
 * - 发生可恢复 `IOException`（断网、EOF、重置连接）或 429/5xx 限流超时时自动退避并从最新 `.part` 断点接力续下；
 * - 下载完成后执行完整 SHA-256 校验，损坏则清理 `.part` 重下，最终原子替换目标文件。
 */
internal class ResumableFileDownloader(
    private val http: OkHttpClient,
    private val retryPolicy: OciHttpRetryPolicy = OciHttpRetryPolicy(),
) {
    suspend fun download(
        url: String,
        target: File,
        expectedSha256: String,
        sourceLabel: String,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): File {
        val expected = normalizeSha256(expectedSha256)
        if (target.isFile && sha256(target) == expected) {
            val len = target.length()
            onProgress(
                DownloadProgress(
                    downloadedBytes = len,
                    totalBytes = len,
                    activeSource = sourceLabel,
                    resumedBytes = len,
                ),
            )
            return target
        }
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, "${target.name}.part")

        var checksumAttempt = 0
        while (true) {
            checksumAttempt++
            val actual = downloadWithResumeRetries(
                url = url,
                partial = partial,
                sourceLabel = sourceLabel,
                onProgress = onProgress,
            )
            if (actual == expected) {
                atomicReplaceFile(partial, target)
                return target
            }
            partial.delete()
            if (checksumAttempt >= MAX_CHECKSUM_ATTEMPTS) {
                check(false) {
                    "下载文件摘要校验失败：期望 $expected，实际 $actual（来源：$sourceLabel）"
                }
            }
        }
    }

    private suspend fun downloadWithResumeRetries(
        url: String,
        partial: File,
        sourceLabel: String,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): String {
        val meter = DownloadSpeedMeter()
        var httpAttempt = 0
        while (true) {
            httpAttempt++
            currentCoroutineContext().ensureActive()
            val existing = if (partial.isFile) partial.length() else 0L
            meter.reset(existing)
            val md = MessageDigest.getInstance("SHA-256")
            if (existing > 0L) {
                partial.inputStream().use { hashInto(md, it) }
            }
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", PROOT_DISTRO_USER_AGENT)
                .apply { if (existing > 0L) header("Range", "bytes=$existing-") }
                .build()

            var retryDelayMs: Long? = null
            try {
                http.newCall(request).execute().use { response ->
                    val code = response.code
                    when (code) {
                        206 -> {
                            val total = parseTotalLength(response.header("Content-Length"), response.header("Content-Range"), existing)
                            val completedDigest = streamIntoFile(
                                input = response.body.byteStream(),
                                partial = partial,
                                append = true,
                                startOffset = existing,
                                totalBytes = total,
                                resumedBytes = existing,
                                md = md,
                                sourceLabel = sourceLabel,
                                meter = meter,
                                onProgress = onProgress,
                            )
                            return completedDigest
                        }
                        200 -> {
                            if (existing > 0L) {
                                partial.delete()
                                md.reset()
                            }
                            meter.reset(0L)
                            val total = response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                            return streamIntoFile(
                                input = response.body.byteStream(),
                                partial = partial,
                                append = false,
                                startOffset = 0L,
                                totalBytes = total,
                                resumedBytes = 0L,
                                md = md,
                                sourceLabel = sourceLabel,
                                meter = meter,
                                onProgress = onProgress,
                            )
                        }
                        416 -> {
                            return if (partial.isFile) sha256(partial) else ""
                        }
                        else -> {
                            if (retryPolicy.isRetryableStatus(code, response.headers) &&
                                httpAttempt < retryPolicy.maxAttempts
                            ) {
                                retryDelayMs = retryPolicy.retryDelayMillis(code, response.headers)
                            } else {
                                check(false) { "下载 RootFS 失败 HTTP $code（$url）" }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (!retryPolicy.isRetryableException(io) || httpAttempt >= retryPolicy.maxAttempts) {
                    throw io
                }
                retryDelayMs = retryPolicy.retryDelayMillis(500, Headers.headersOf())
            }

            retryDelayMs?.let { delayMs ->
                currentCoroutineContext().ensureActive()
                retryPolicy.sleepSuspend(delayMs)
            }
        }
    }

    private suspend fun streamIntoFile(
        input: InputStream,
        partial: File,
        append: Boolean,
        startOffset: Long,
        totalBytes: Long?,
        resumedBytes: Long,
        md: MessageDigest,
        sourceLabel: String,
        meter: DownloadSpeedMeter,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): String {
        var count = startOffset
        input.use { stream ->
            FileOutputStream(partial, append).use { output ->
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    output.write(buffer, 0, read)
                    md.update(buffer, 0, read)
                    count += read
                    val (bps, eta) = meter.record(count, totalBytes)
                    onProgress(
                        DownloadProgress(
                            downloadedBytes = count,
                            totalBytes = totalBytes,
                            bytesPerSecond = bps,
                            etaSeconds = eta,
                            activeSource = sourceLabel,
                            resumedBytes = resumedBytes,
                        ),
                    )
                }
                output.fd.sync()
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun parseTotalLength(
        contentLengthHeader: String?,
        contentRangeHeader: String?,
        existingOffset: Long,
    ): Long? {
        val rangeTotal = contentRangeHeader
            ?.substringAfter('/', "")
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
        if (rangeTotal != null) return rangeTotal
        val delta = contentLengthHeader?.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return existingOffset + delta
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val MAX_CHECKSUM_ATTEMPTS = 2

        private fun normalizeSha256(raw: String): String {
            val cleaned = raw.trim().removePrefix("sha256:").lowercase()
            require(cleaned.matches(Regex("[0-9a-f]{64}"))) { "非法 SHA-256 摘要：$raw" }
            return cleaned
        }

        internal fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { hashInto(md, it) }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun hashInto(md: MessageDigest, input: InputStream) {
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n > 0) md.update(buffer, 0, n)
            }
        }
    }
}
