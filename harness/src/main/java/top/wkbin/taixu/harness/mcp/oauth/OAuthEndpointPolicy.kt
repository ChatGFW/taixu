package top.wkbin.taixu.harness.mcp.oauth

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response

internal const val MAX_OAUTH_RESPONSE_BYTES = 256L * 1024

private val BLOCKED_METADATA_HOSTS = setOf(
    "169.254.169.254",
    "metadata.google.internal",
    "metadata.goog",
    "metadata",
    "100.100.100.200",
    "fd00:ec2::254",
    "0.0.0.0",
)

/**
 * 强化 OAuth 端点安全校验：
 * - 复用 [OAuthEndpointPolicy.requireSecure]（强制 HTTPS，仅允许 loopback 使用 HTTP 以兼容本地自环/MockWebServer）；
 * - 显式拦截云实例元数据与链路本地地址（`169.254.169.254`、`169.254.*`、`metadata.google.internal`、`fe80:*` 等），
 *   即使伪装为 `https://` 也一律拒绝，阻断恶意 MCP 服务通过 OAuth 发现元数据实施 SSRF。
 */
fun OAuthEndpointPolicy.requireSecureEndpoint(url: String): String {
    val trimmed = url.trim()
    requireSecure(trimmed)
    val uri = URI(trimmed)
    require(uri.userInfo == null) { "OAuth endpoint 不允许包含用户信息" }
    val rawHost = uri.host?.trim()?.lowercase().orEmpty()
    val host = rawHost.removeSurrounding("[", "]")
    require(host.isNotBlank()) { "OAuth endpoint 缺少 host" }
    require(!isBlockedCloudMetadataHost(host)) {
        "OAuth endpoint 禁止访问云元数据或链路本地地址: $host"
    }
    return trimmed
}

private fun isBlockedCloudMetadataHost(host: String): Boolean {
    val normalized = host.trimEnd('.')
    if (normalized in BLOCKED_METADATA_HOSTS) return true
    if (normalized.endsWith(".metadata.google.internal")) return true
    if (normalized.startsWith("169.254.")) return true
    if (normalized.startsWith("fe80:") || normalized.startsWith("fe80%")) return true
    if (normalized.startsWith("::ffff:169.254.")) return true
    return false
}

/** 禁用自动重定向，防止已通过 HTTPS 校验的 OAuth 端点通过 30x 跳转到明文或云元数据地址。 */
internal fun OkHttpClient.withoutOAuthRedirects(): OkHttpClient = newBuilder()
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

/** 挂载协程取消的异步 OkHttp 调用：父协程取消时立即 `call.cancel()` 释放连接。 */
internal suspend fun Call.awaitOAuthResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) continuation.resume(response) else response.close()
        }
    })
}

/** 有界读取响应体（默认上限 256 KiB），同时覆盖固定 Content-Length 与 chunked 传输，防止巨型响应打爆堆内存。 */
internal fun readBoundedOAuthBody(response: Response, maxBytes: Long = MAX_OAUTH_RESPONSE_BYTES): String {
    val declared = response.body.contentLength()
    check(declared <= maxBytes) { "OAuth 响应体过大（$declared 字节，上限 $maxBytes）" }
    return response.body.byteStream().use { input ->
        val out = ByteArrayOutputStream(if (declared > 0) declared.toInt() else 4096)
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            check(total <= maxBytes) { "OAuth 响应体超过安全上限（已读 $total 字节，上限 $maxBytes）" }
            out.write(buffer, 0, read)
        }
        out.toByteArray().toString(Charsets.UTF_8)
    }
}
