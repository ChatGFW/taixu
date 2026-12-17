package top.wkbin.taixu.harness.webfetch

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import top.wkbin.taixu.harness.JsonArgs
import top.wkbin.taixu.harness.core.ToolBackend

data class FetchUrlToolRequest(
    val args: JsonObject,
    val sessionId: String,
    val progressReporter: (suspend (String) -> Unit)? = null,
)

/**
 * 网页抓取与运行期分页快照读取后端（`fetch_url`）。
 *
 * 契约：
 * - 初次传 `url` 抓取网页（30s 超时、最多 5 跳同源/安全重定向、2 MiB 有界流读），提取文本存入
 *   [WebDocumentSnapshotStore]，返回首页及 `document_id` / `next_offset_chars` / `has_more`；
 * - 后续传 `document_id` + `offset_chars` 分页续读（零网络开销），缓存淘汰时返回 `WEB_DOCUMENT_EXPIRED`。
 */
class FetchUrlToolBackend(
    httpClient: OkHttpClient,
    private val store: WebDocumentSnapshotStore,
    dns: Dns = Dns.SYSTEM,
    private val allowPrivateForTest: Boolean = false,
) : ToolBackend<FetchUrlToolRequest, Pair<Boolean, String>> {

    private val client = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .proxy(Proxy.NO_PROXY)
        .dns(WebFetchNetworkGuard.SafePublicDns(dns, allowPrivateForTest))
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    override suspend fun execute(request: FetchUrlToolRequest): Pair<Boolean, String> {
        val url = JsonArgs.optionalString(request.args, "url")?.trim().orEmpty()
        val documentId = JsonArgs.optionalString(request.args, "document_id")?.trim().orEmpty()
        val offsetChars = JsonArgs.optionalLong(request.args, "offset_chars", 0L, 0L, Int.MAX_VALUE.toLong()).toInt()
        val maxChars = JsonArgs.optionalLong(
            request.args,
            "max_chars",
            DEFAULT_PAGE_CHARS.toLong(),
            MIN_PAGE_CHARS.toLong(),
            MAX_PAGE_CHARS.toLong(),
        ).toInt()
        val format = JsonArgs.optionalString(request.args, "format")?.trim()?.lowercase()
            ?.takeIf { it in SUPPORTED_FORMATS } ?: "markdown"

        if (documentId.isNotEmpty() && url.isEmpty()) {
            val page = store.readPage(request.sessionId, documentId, offsetChars, maxChars)
                ?: return false to "[${WebDocumentSnapshotStore.ERROR_WEB_DOCUMENT_EXPIRED}] " +
                    "网页快照 $documentId 已过期或被淘汰（每会话最多保留 ${WebDocumentSnapshotStore.MAX_DOCS_PER_SESSION} 篇），" +
                    "请重新传入原始 url 抓取后再翻页。"
            return true to formatPage(page)
        }

        if (url.isEmpty()) {
            return false to "fetch_url 至少需要提供 url（新抓取）或 document_id（翻页续读）。"
        }

        request.progressReporter?.invoke("正在抓取网页：${url.take(60)}")
        return try {
            val fetched = fetchWithRedirects(url)
            val contentTypeLower = fetched.contentType.lowercase()
            val (title, extracted) = withContext(Dispatchers.Default) {
                val isHtml = contentTypeLower.contains("html") || looksLikeHtml(fetched.body)
                val parsedTitle = if (isHtml) HtmlTextExtractor.extractTitle(fetched.body) else ""
                val parsedBody = when {
                    format == "raw" -> fetched.body
                    isHtml && format == "text" -> HtmlTextExtractor.toPlainText(fetched.body)
                    isHtml -> HtmlTextExtractor.toMarkdown(fetched.body)
                    else -> fetched.body
                }.ifBlank { "[页面正文为空]" }
                parsedTitle to parsedBody
            }

            val snapshot = store.save(
                sessionId = request.sessionId,
                url = url,
                finalUrl = fetched.finalUrl,
                title = title,
                contentType = fetched.contentType,
                format = format,
                rawText = extracted,
                sourceTruncated = fetched.bodyTruncated,
            )
            val page = store.readPage(request.sessionId, snapshot.documentId, offsetChars, maxChars)
                ?: return false to "未能读取刚保存的网页快照 ${snapshot.documentId}。"
            true to formatPage(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IllegalArgumentException) {
            false to "fetch_url 参数或目标地址被拒绝：${error.message ?: "非法 URL"}"
        } catch (error: Exception) {
            false to "fetch_url 抓取失败：${error.message ?: error::class.simpleName}。若目标需要保存文件，可改用 download 工具。"
        }
    }

    private data class FetchedPayload(
        val finalUrl: String,
        val contentType: String,
        val body: String,
        val bodyTruncated: Boolean,
    )

    private suspend fun fetchWithRedirects(initialUrl: String): FetchedPayload = withContext(Dispatchers.IO) {
        var currentUrl = WebFetchNetworkGuard.parseAndValidateHttpUrl(initialUrl, allowPrivateForTest)
        var redirects = 0
        while (true) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.5")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { response ->
                if (response.code in REDIRECT_CODES) {
                    val location = response.header("Location")?.trim()
                        ?: throw IOException("HTTP ${response.code} 缺少 Location 响应头")
                    if (++redirects > MAX_REDIRECTS) {
                        throw IOException("重定向次数超过上限 ($MAX_REDIRECTS)")
                    }
                    currentUrl = WebFetchNetworkGuard.resolveRedirect(currentUrl, location, allowPrivateForTest)
                    return@use null
                }
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} ${response.message}")
                }
                val contentType = response.header("Content-Type").orEmpty()
                val charset = response.body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val (bytes, truncated) = readBoundedBytes(response.body.byteStream(), MAX_BODY_BYTES)
                return@withContext FetchedPayload(
                    finalUrl = currentUrl.toString(),
                    contentType = contentType,
                    body = bytes.toString(charset.safeTextCharset()),
                    bodyTruncated = truncated,
                )
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun formatPage(page: WebDocumentPage): String = buildString {
        val snap = page.snapshot
        appendLine("document_id: ${snap.documentId}")
        appendLine("url: ${snap.url}")
        if (snap.finalUrl != snap.url) appendLine("final_url: ${snap.finalUrl}")
        if (snap.title.isNotBlank()) appendLine("title: ${snap.title}")
        if (snap.contentType.isNotBlank()) appendLine("content_type: ${snap.contentType}")
        appendLine(
            "offset_chars: ${page.offsetChars} | returned_chars: ${page.returnedChars} | " +
                "total_chars: ${page.totalChars} | has_more: ${page.hasMore} | source_truncated: ${snap.sourceTruncated}",
        )
        if (page.nextOffsetChars != null) {
            appendLine("next_offset_chars: ${page.nextOffsetChars} (续读请传 document_id=\"${snap.documentId}\", offset_chars=${page.nextOffsetChars})")
        }
        appendLine("---")
        append(page.content)
    }

    companion object {
        const val TIMEOUT_SECONDS = 30L
        const val MAX_REDIRECTS = 5
        const val MAX_BODY_BYTES = 2 * 1024 * 1024
        const val DEFAULT_PAGE_CHARS = 12_000
        const val MIN_PAGE_CHARS = 1_000
        const val MAX_PAGE_CHARS = 20_000
        private const val USER_AGENT = "TaiXu-Fetch/1.0 (+https://github.com/wkbin/LinuxAIRuntime)"
        private val SUPPORTED_FORMATS = setOf("markdown", "text", "raw")
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        internal fun validateTargetUrl(rawUrl: String): String =
            WebFetchNetworkGuard.parseAndValidateHttpUrl(rawUrl).toString()

        private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): Pair<ByteArray, Boolean> {
            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var total = 0
            var truncated = false
            stream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val remaining = maxBytes - total
                    if (read > remaining) {
                        if (remaining > 0) out.write(buffer, 0, remaining)
                        truncated = true
                        break
                    }
                    out.write(buffer, 0, read)
                    total += read
                }
            }
            return out.toByteArray() to truncated
        }

        private fun Charset.safeTextCharset(): Charset =
            if (name().equals("ISO-8859-1", ignoreCase = true)) Charsets.UTF_8 else this

        private fun looksLikeHtml(text: String): Boolean {
            val head = text.trimStart().take(64).lowercase()
            return head.startsWith("<!doctype html") || head.startsWith("<html")
        }
    }
}
