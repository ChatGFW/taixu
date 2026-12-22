package top.wkbin.taixu.harness.diagnostics

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** OTLP/HTTP 导出的回执结果。 */
sealed interface OtlpReceipt {
    data object Accepted : OtlpReceipt
    data class AcceptedWithWarning(val message: String) : OtlpReceipt
    data class Rejected(val spans: Long, val message: String) : OtlpReceipt
    data class HttpError(val code: Int) : OtlpReceipt
}

/**
 * 安全的 OTLP/HTTP Protobuf 发送器：
 * - 强制 HTTPS，仅允许对本地/局域网地址使用明文 HTTP；
 * - 禁用重定向与自动重试；明文本地端点额外禁止代理并过滤 DNS 结果防止 DNS Rebinding；
 * - 严格校验自定义认证头名称/值，禁止覆盖保留头；
 * - 限制回执体积上限（64 KiB）并解析 `ExportTraceServiceResponse`。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
object OtlpTraceSender {
    private const val MAX_ACK_BYTES = 65_536L
    private val PROTOBUF_MEDIA_TYPE = "application/x-protobuf".toMediaType()
    private val HEADER_NAME_REGEX = Regex("[!#$%&'*+.^_`|~0-9a-zA-Z-]+")
    private val RESERVED_HEADERS = setOf(
        "host", "content-length", "content-type", "content-encoding", "transfer-encoding",
        "connection", "proxy-connection", "proxy-authorization", "accept", "accept-encoding",
        "te", "trailer", "upgrade", "expect", "cookie",
    )

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val localClient: OkHttpClient by lazy {
        defaultClient.newBuilder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    Dns.SYSTEM.lookup(hostname)
                        .filter { isLocalAddress(it) }
                        .ifEmpty { throw UnknownHostException("Local address required for plaintext OTLP endpoint") }
            })
            .build()
    }

    /** 校验 OTLP 接收端点 URL：拒绝 userinfo、fragment 与非本地明文 HTTP。 */
    fun validateEndpoint(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()?.takeIf { url ->
        url.username.isEmpty() &&
            url.password.isEmpty() &&
            url.fragment == null &&
            (url.isHttps || isLocalHost(url.host))
    }

    /** 校验自定义认证头：允许空值（表示不附加头）；否则须为合法且非保留的 HTTP 头名与 ASCII 值。 */
    fun isValidHeader(name: String, value: String): Boolean = value.isEmpty() || (
        HEADER_NAME_REGEX.matches(name) &&
            name.lowercase() !in RESERVED_HEADERS &&
            value.isNotBlank() &&
            value.all { it.code in 32..126 || it == '\t' }
        )

    suspend fun send(
        payload: ByteArray,
        endpointUrl: String,
        authHeaderName: String = "",
        authHeaderValue: String = "",
        clientOverride: OkHttpClient? = null,
    ): OtlpReceipt = withContext(Dispatchers.IO) {
        val url = requireNotNull(validateEndpoint(endpointUrl)) { "Invalid OTLP traces endpoint" }
        require(isValidHeader(authHeaderName, authHeaderValue)) { "Invalid OTLP authentication header" }
        val body = object : RequestBody() {
            override fun contentType() = PROTOBUF_MEDIA_TYPE
            override fun contentLength() = payload.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                sink.write(payload)
            }
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", PROTOBUF_MEDIA_TYPE.toString())
            .apply { if (authHeaderValue.isNotEmpty()) header(authHeaderName, authHeaderValue) }
            .post(body)
            .build()
        val client = clientOverride ?: if (url.isHttps) defaultClient else localClient
        val call = client.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val result = parseReceipt(it)
                            if (continuation.isActive) continuation.resume(result)
                        } catch (e: IOException) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        } catch (t: Throwable) {
                            // 畸形 protobuf 响应可能抛 IllegalArgumentException/IllegalStateException，绝不让回调挂起协程。
                            if (continuation.isActive) {
                                continuation.resumeWithException(IOException("Malformed OTLP response: ${t.message}", t))
                            }
                        }
                    }
                }
            })
        }
    }

    private fun parseReceipt(response: Response): OtlpReceipt {
        if (response.code != 200) return OtlpReceipt.HttpError(response.code)
        val body = response.body
        val type = body.contentType()
        if (type?.type != PROTOBUF_MEDIA_TYPE.type || type.subtype != PROTOBUF_MEDIA_TYPE.subtype) {
            throw IOException("Invalid OTLP acknowledgement content type")
        }
        val source = body.source()
        if (source.request(MAX_ACK_BYTES + 1)) {
            throw IOException("Oversized OTLP acknowledgement")
        }
        val ack = OtlpTraceEncoder.decodeExportResponse(source.readByteArray())
        if (ack.rejectedSpans < 0L) throw IOException("Invalid negative rejected_spans")
        return when {
            ack.rejectedSpans > 0L -> OtlpReceipt.Rejected(ack.rejectedSpans, ack.errorMessage)
            ack.errorMessage.isNotEmpty() -> OtlpReceipt.AcceptedWithWarning(ack.errorMessage)
            else -> OtlpReceipt.Accepted
        }
    }

    private val IPV4_LITERAL_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

    private fun isIpLiteral(host: String): Boolean = IPV4_LITERAL_REGEX.matches(host) || ':' in host

    internal fun isLocalHost(host: String): Boolean {
        val h = host.trim().trimStart('[').trimEnd(']').lowercase()
        if (h == "localhost" || h.endsWith(".local")) return true
        if (h == "::1") return true
        // 仅解析 IP 字面量，避免 validateEndpoint 在主线程对域名触发同步 DNS。
        if (!isIpLiteral(h)) return false
        val parsed = runCatching { InetAddress.getByName(h) }.getOrNull()
        return parsed != null && isLocalAddress(parsed)
    }

    private fun isLocalAddress(addr: InetAddress): Boolean {
        // 显式排除链路本地地址（含云元数据 169.254.169.254 与 IPv6 fe80::/10）。
        if (addr.isLinkLocalAddress) return false
        if (addr.isLoopbackAddress) return true
        return when (addr) {
            is Inet4Address -> {
                val b = addr.address
                val o0 = b[0].toInt() and 0xFF
                val o1 = b[1].toInt() and 0xFF
                o0 == 10 || (o0 == 172 && o1 in 16..31) || (o0 == 192 && o1 == 168)
            }
            is Inet6Address -> {
                val first = addr.address[0].toInt() and 0xFF
                (first and 0xFE) == 0xFC // ULA fc00::/7
            }
            else -> false
        }
    }
}
