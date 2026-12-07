package top.wkbin.taixu.runtime.rootfs

import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLException
import kotlin.math.ceil
import kotlin.math.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class OciRegistryRateLimitException(
    message: String,
    val retryAfterSeconds: Double? = null,
    val statusCode: Int = 429,
) : IllegalStateException(message)

internal class OciRegistryAuthException(
    message: String,
    val statusCode: Int,
) : IllegalStateException(message)

/**
 * 对齐 proot-distro 5.10.1 (43c73e8) 的 HTTP 重试与限流策略：
 * - 429 / 503 尊重 `Retry-After`（超过 60s 立即失败，不静默等待）；
 * - 429 携带 `RateLimit-Remaining: 0` / `X-RateLimit-Remaining: 0` 时立即失败；
 * - 识别中继 Docker Hub 的第三方源（`Docker-RateLimit-Source`）并给出直连提示；
 * - 401 / 403、SSL/TLS 失败及 HTTPS 降级重定向不重试，并立即关闭失败响应体。
 */
internal class OciHttpRetryPolicy(
    val maxAttempts: Int = 3,
    private val baseRetryDelayMillis: Long = 5_000L,
    private val maxRetryAfterSeconds: Long = MAX_RETRY_AFTER_SECONDS,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    private val sleepBlocking: (Long) -> Unit = Thread::sleep,
    val sleepSuspend: suspend (Long) -> Unit = { delay(it) },
) {
    fun parseRetryAfterSeconds(headers: Headers): Double? {
        val raw = headers["Retry-After"]?.trim() ?: return null
        if (DELTA_SECONDS_RE.matches(raw)) {
            return raw.toDoubleOrNull() ?: Double.POSITIVE_INFINITY
        }
        val parsedDate = parseHttpDateMillis(raw) ?: return null
        return maxOf(0.0, (parsedDate - nowEpochMillis()) / 1000.0)
    }

    fun isQuotaSpent(headers: Headers): Boolean = QUOTA_REMAINING_HEADERS.any { name ->
        val raw = headers[name]?.trim() ?: return@any false
        QUOTA_SPENT_RE.matches(raw)
    }

    fun isRetryableStatus(code: Int, headers: Headers): Boolean {
        if (code in RETRY_LATER_CODES) {
            val wait = parseRetryAfterSeconds(headers)
            if (wait != null) return wait <= maxRetryAfterSeconds.toDouble()
            return !(code == 429 && isQuotaSpent(headers))
        }
        if (code in 400..499) return code == 408
        return code >= 500
    }

    fun retryDelayMillis(code: Int, headers: Headers): Long {
        if (code in RETRY_LATER_CODES) {
            val wait = parseRetryAfterSeconds(headers)
            if (wait != null) {
                val cappedSec = ceil(minOf(wait, maxRetryAfterSeconds.toDouble())).toLong()
                return maxOf(baseRetryDelayMillis, cappedSec * 1000L)
            }
        }
        return baseRetryDelayMillis
    }

    fun formatWaitText(seconds: Double): String = when {
        !seconds.isFinite() || seconds >= 86_400.0 -> "超过 1 天"
        seconds >= 5_400.0 -> "约 ${round(seconds / 3600.0).toLong()} 小时"
        seconds >= 90.0 -> "约 ${round(seconds / 60.0).toLong()} 分钟"
        else -> "${ceil(seconds).toLong().coerceAtLeast(1L)} 秒"
    }

    fun isDockerHubRelay(endpointHost: String, responseUrl: HttpUrl, headers: Headers): Boolean {
        val host = endpointHost.trim().lowercase()
        if (host.isEmpty() || host in DOCKER_HUB_HOSTS) return false
        if (headers["Docker-RateLimit-Source"] == null) return false
        return responseUrl.host.equals(host, ignoreCase = true)
    }

    fun rateLimitedMessage(
        imageRef: String,
        endpointHost: String,
        response: Response,
        hasCredentials: Boolean = false,
    ): String {
        val normalizedHost = endpointHost.trim().lowercase()
        val isDockerHub = normalizedHost.isEmpty() || normalizedHost in DOCKER_HUB_HOSTS
        val who = if (isDockerHub) "Docker Hub" else "Registry '$endpointHost'"
        val wait = parseRetryAfterSeconds(response.headers)
        val whenText = wait?.takeIf { it > 0.0 }?.let { "${formatWaitText(it)}后" } ?: "稍后"
        if (hasCredentials) {
            return "$who 拒绝提供 '$imageRef'（HTTP 429 Too Many Requests）：当前账号已触发拉取限流，请${whenText}重试。"
        }
        if (isDockerHubRelay(endpointHost, response.request.url, response.headers)) {
            return "镜像源 '$endpointHost' 拒绝提供 '$imageRef'（HTTP 429 Too Many Requests）：该源将请求中继至 Docker Hub，所有匿名用户共享同一配额。请切换为官方 Docker Hub 线路直接拉取，或${whenText}重试。"
        }
        if (isDockerHub) {
            return "Docker Hub 拒绝提供 '$imageRef'（HTTP 429 Too Many Requests）：已触发匿名拉取限流（移动或共享网络通常多人共用同一出口 IP）。请${whenText}重试，或切换镜像线路。"
        }
        return "Registry '$endpointHost' 拒绝提供 '$imageRef'（HTTP 429 Too Many Requests）：已触发限流，请${whenText}重试。"
    }

    fun authDeniedMessage(imageRef: String, code: Int, hasCredentials: Boolean): String = if (hasCredentials) {
        "访问 '$imageRef' 被拒绝（HTTP $code），请检查凭据及账号拉取权限。"
    } else {
        "未授权访问 '$imageRef'（HTTP $code）：镜像不存在或为私有镜像。"
    }

    fun isRetryableException(error: IOException): Boolean {
        if (error is SSLException) return false
        if (error.message?.contains("HTTPS 重定向到 HTTP") == true) return false
        return true
    }

    fun <T> executeBlocking(
        requestFactory: () -> Request,
        client: OkHttpClient,
        imageRef: String,
        endpointHost: String,
        hasCredentials: Boolean = false,
        onSuccess: (Response) -> T,
    ): T {
        var attempt = 0
        while (true) {
            attempt++
            try {
                client.newCall(requestFactory()).execute().use { response ->
                    if (response.isSuccessful) return onSuccess(response)
                    val code = response.code
                    if (code == 401 || code == 403) {
                        throw OciRegistryAuthException(authDeniedMessage(imageRef, code, hasCredentials), code)
                    }
                    if (!isRetryableStatus(code, response.headers) || attempt >= maxAttempts) {
                        if (code == 429) {
                            throw OciRegistryRateLimitException(
                                rateLimitedMessage(imageRef, endpointHost, response, hasCredentials),
                                parseRetryAfterSeconds(response.headers),
                            )
                        }
                        error("Registry 请求失败 HTTP $code: ${response.request.url}")
                    }
                    val delayMs = retryDelayMillis(code, response.headers)
                    response.close()
                    sleepBlocking(delayMs)
                }
            } catch (io: IOException) {
                if (!isRetryableException(io) || attempt >= maxAttempts) throw io
                sleepBlocking(baseRetryDelayMillis)
            }
        }
    }

    suspend fun <T> executeSuspend(
        requestFactory: () -> Request,
        client: OkHttpClient,
        imageRef: String,
        endpointHost: String,
        hasCredentials: Boolean = false,
        onSuccess: suspend (Response) -> T,
    ): T {
        var attempt = 0
        while (true) {
            attempt++
            currentCoroutineContext().ensureActive()
            try {
                client.newCall(requestFactory()).execute().use { response ->
                    if (response.isSuccessful) return onSuccess(response)
                    val code = response.code
                    if (code == 401 || code == 403) {
                        throw OciRegistryAuthException(authDeniedMessage(imageRef, code, hasCredentials), code)
                    }
                    if (!isRetryableStatus(code, response.headers) || attempt >= maxAttempts) {
                        if (code == 429) {
                            throw OciRegistryRateLimitException(
                                rateLimitedMessage(imageRef, endpointHost, response, hasCredentials),
                                parseRetryAfterSeconds(response.headers),
                            )
                        }
                        error("Registry 请求失败 HTTP $code: ${response.request.url}")
                    }
                    val delayMs = retryDelayMillis(code, response.headers)
                    response.close()
                    sleepSuspend(delayMs)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (!isRetryableException(io) || attempt >= maxAttempts) throw io
                sleepSuspend(baseRetryDelayMillis)
            }
        }
    }

    private fun parseHttpDateMillis(value: String): Long? {
        for (pattern in HTTP_DATE_PATTERNS) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val pos = ParsePosition(0)
            val date = fmt.parse(value, pos)
            if (date != null && pos.index == value.length) return date.time
        }
        return null
    }

    companion object {
        const val MAX_RETRY_AFTER_SECONDS = 60L
        private val RETRY_LATER_CODES = setOf(429, 503)
        private val QUOTA_REMAINING_HEADERS = listOf("RateLimit-Remaining", "X-RateLimit-Remaining")
        private val QUOTA_SPENT_RE = Regex("0+[ \\t]*(?:;.*)?")
        private val DELTA_SECONDS_RE = Regex("[0-9]+")
        private val DOCKER_HUB_HOSTS = setOf("docker.io", "index.docker.io", "registry-1.docker.io", "auth.docker.io")
        private val HTTP_DATE_PATTERNS = listOf(
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEEE, dd-MMM-yy HH:mm:ss z",
            "EEE MMM d HH:mm:ss yyyy",
        )
    }
}
