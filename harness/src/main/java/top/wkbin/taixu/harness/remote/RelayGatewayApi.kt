package top.wkbin.taixu.harness.remote

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** 配对凭证；故意不使用 data class 以免 `toString()` 意外打印 [deviceToken]。 */
class RelayPairing(val gateway: String, val deviceToken: String)

@Serializable
private data class RelayPairRequest(val code: String)

@Serializable
private data class RelayPairResponse(val deviceToken: String, val mcpUrl: String)

/**
 * 自建 Relay 网关 HTTP 配对/解绑客户端。仅接受 HTTPS 源地址（单测可显式开启回环 HTTP）。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class RelayGatewayApi(
    val url: HttpUrl,
    private val http: OkHttpClient = defaultHttpClient(),
) {
    class Failure(val unauthorized: Boolean = false, val rateLimited: Boolean = false) :
        IOException("Remote gateway request failed")

    suspend fun pair(code: String): RelayPairing {
        require(code.length in 8..64) { "Pairing code length must be 8..64" }
        val payload = json.encodeToString(RelayPairRequest.serializer(), RelayPairRequest(code))
        val request = Request.Builder()
            .url(url.newBuilder().encodedPath("/pair").build())
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        val raw = exchange(request, acceptRevoked = false)
        val paired = runCatching { json.decodeFromString(RelayPairResponse.serializer(), raw) }
            .getOrElse { throw Failure() }
        val expectedMcp = url.newBuilder().encodedPath("/mcp").build().toString()
        if (!DEVICE_TOKEN.matches(paired.deviceToken) || paired.mcpUrl != expectedMcp) throw Failure()
        return RelayPairing(url.toString(), paired.deviceToken)
    }

    suspend fun unpair(deviceToken: String) {
        val request = Request.Builder()
            .url(url.newBuilder().encodedPath("/device").build())
            .header("Authorization", "Bearer $deviceToken")
            .delete()
            .build()
        exchange(request, acceptRevoked = true)
    }

    private suspend fun exchange(request: Request, acceptRevoked: Boolean): String = try {
        val call = http.newCall(request)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val text = readResponse(it, acceptRevoked)
                            if (cont.isActive) cont.resume(text)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                }
            })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Failure) {
        throw e
    } catch (_: Exception) {
        throw Failure()
    }

    private fun readResponse(response: Response, acceptRevoked: Boolean): String {
        if (acceptRevoked && response.code == 401) return ""
        val body = response.body
        if (!response.isSuccessful || body.contentLength() > MAX_PAIR_BODY) {
            val code = parseGatewayError(response)
            throw Failure(unauthorized = code == "invalid_pairing_code", rateLimited = code == "access_denied")
        }
        val source = body.source()
        if (source.request(MAX_PAIR_BODY + 1)) throw Failure()
        val text = source.readUtf8()
        if (text.length > MAX_PAIR_BODY) throw Failure()
        return text
    }

    private fun parseGatewayError(response: Response): String? {
        if (response.code !in setOf(401, 403)) return null
        val text = runCatching { response.peekBody(MAX_PAIR_BODY).string() }.getOrNull() ?: return null
        return runCatching {
            ((json.parseToJsonElement(text) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull
        }.getOrNull()
    }

    companion object {
        private const val MAX_PAIR_BODY = 16_384L
        private val JSON_MEDIA = "application/json".toMediaType()
        private val DEVICE_TOKEN = Regex("[A-Za-z0-9_-]{43}")
        private val json = Json { ignoreUnknownKeys = true }

        fun parseOrigin(raw: String, allowLoopbackHttp: Boolean = false): HttpUrl {
            val u = raw.trim().toHttpUrl()
            require(u.username.isEmpty() && u.password.isEmpty() && u.query == null && u.fragment == null && u.encodedPath == "/") {
                "Use an HTTPS gateway origin"
            }
            require(u.isHttps || (allowLoopbackHttp && u.scheme == "http" && u.host in setOf("127.0.0.1", "::1"))) {
                "Use HTTPS"
            }
            return u
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
