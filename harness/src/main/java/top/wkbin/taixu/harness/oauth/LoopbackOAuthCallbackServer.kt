package top.wkbin.taixu.harness.oauth

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import top.wkbin.taixu.harness.mcp.oauth.OAuthPkce

/**
 * 仅绑定 `127.0.0.1` 的一次性 OAuth Loopback 回调接收器（默认用于 Codex `127.0.0.1:1455/auth/callback`）。
 * 使用完或协程取消后立即释放套接字；绝不绑定 `0.0.0.0`。
 */
internal class LoopbackOAuthCallbackServer(
    port: Int = CODEX_CALLBACK_PORT,
    private val expectedPath: String = CODEX_CALLBACK_PATH,
) : Closeable {
    private val socket = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))

    val redirectUri: String
        get() = "http://localhost:${socket.localPort}$expectedPath"

    val localPort: Int
        get() = socket.localPort

    @OptIn(InternalCoroutinesApi::class)
    suspend fun awaitAuthorizationCode(expectedState: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): String =
        withContext(Dispatchers.IO) {
            val deadlineMs = System.currentTimeMillis() + timeoutMs
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion(onCancelling = true) { close() }
            try {
                while (true) {
                    val remaining = deadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) throw java.net.SocketTimeoutException("OAuth 登录回调等待超时")
                    socket.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    socket.accept().use { client ->
                        try {
                            client.soTimeout = 5_000
                            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                            val requestLine = reader.readLine().orEmpty()
                            if (requestLine.isBlank()) return@use
                            while (true) {
                                val header = reader.readLine() ?: break
                                if (header.isEmpty()) break
                            }
                            val target = requestLine.split(' ').getOrNull(1).orEmpty()
                            val uri = runCatching { URI("http://127.0.0.1$target") }.getOrNull()
                            if (uri == null || uri.path != expectedPath) {
                                writeHtmlResponse(client.getOutputStream(), 404, "Not Found")
                                return@use
                            }
                            val params = runCatching { parseQuery(uri.rawQuery.orEmpty()) }.getOrElse {
                                writeHtmlResponse(client.getOutputStream(), 400, "Malformed query string.")
                                return@use
                            }
                            val actualState = params["state"].orEmpty()
                            if (!OAuthPkce.matchesState(expectedState, actualState)) {
                                writeHtmlResponse(client.getOutputStream(), 400, "Invalid state parameter.")
                                return@use
                            }
                            val error = params["error"]
                            if (!error.isNullOrBlank()) {
                                writeHtmlResponse(client.getOutputStream(), 400, "Authorization rejected: $error")
                                throw IllegalStateException("授权被拒绝：$error")
                            }
                            val code = params["code"]?.takeIf { it.isNotBlank() }
                            if (code == null) {
                                writeHtmlResponse(client.getOutputStream(), 400, "Missing authorization code.")
                                throw IllegalStateException("OAuth 回调缺少 code 参数")
                            }
                            writeHtmlResponse(
                                client.getOutputStream(),
                                200,
                                "登录成功！请返回「太墟」继续使用。",
                            )
                            return@withContext code
                        } catch (_: java.io.IOException) {
                            // 浏览器预连接/中断探测不应终止回调监听，继续等待真正重定向。
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                error("unreachable")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                cancelHandle?.dispose()
            }
        }

    override fun close() {
        runCatching { socket.close() }
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) null
            else {
                val key = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                key to value
            }
        }.toMap()
    }

    private fun writeHtmlResponse(out: java.io.OutputStream, status: Int, message: String) {
        val statusText = if (status == 200) "OK" else "Bad Request"
        val escaped = message
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val html = "<!doctype html><html><meta charset='utf-8'><body style='font-family:sans-serif;padding:24px'><h3>$escaped</h3></body></html>"
        val bodyBytes = html.toByteArray(StandardCharsets.UTF_8)
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(bodyBytes)
        out.flush()
    }

    companion object {
        const val CODEX_CALLBACK_PORT = 1455
        const val CODEX_CALLBACK_PATH = "/auth/callback"
        const val DEFAULT_TIMEOUT_MS = 3 * 60 * 1000L
    }
}
