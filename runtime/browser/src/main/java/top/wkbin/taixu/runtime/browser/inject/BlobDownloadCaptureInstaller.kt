package top.wkbin.taixu.runtime.browser.inject

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** [BlobDownloadCaptureInstaller.readBlobExpression] 的解析结果。 */
data class BlobReadResult(
    val ok: Boolean,
    val status: String = if (ok) "done" else "error",
    val mimeType: String = "",
    val size: Long = 0L,
    val base64: String? = null,
    val error: String? = null,
)

/**
 * `blob:` 下载捕获注入器（[PageScriptInstaller] 实现）：
 * 网页通过 `URL.createObjectURL(blob)` 生成下载链接后往往立刻调用 `revokeObjectURL`，
 * 导致宿主无法事后读取。本注入器在 document-start 阶段包装：
 * - `URL.createObjectURL`：按 FIFO 保留最近 [maxEntries] 个 blob（默认 32）；
 * - `URL.revokeObjectURL`：延迟 [revokeDelayMs]（默认 30s）再移除引用并释放；
 * - `window.__taixuReadBlob(url, maxBytes)`：读取缓存 blob 为 Base64（默认上限 20 MiB）。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class BlobDownloadCaptureInstaller(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val revokeDelayMs: Long = DEFAULT_REVOKE_DELAY_MS,
) : PageScriptInstaller {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val docStartHandles = ConcurrentHashMap<String, ScriptHandler>()
    private val bootstrapScript: String = captureBootstrapScript(maxEntries, revokeDelayMs)

    override fun onWebViewCreated(tabId: String, view: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                docStartHandles[tabId] =
                    WebViewCompat.addDocumentStartJavaScript(view, bootstrapScript, setOf("*"))
            }
        }
    }

    override fun injectFallback(view: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching { view.evaluateJavascript(bootstrapScript, null) }
    }

    override fun verifyInstalled(view: WebView) {
        runCatching {
            view.evaluateJavascript("!!window.__taixuBlobCaptureInstalled") { present ->
                if (present != "true") view.evaluateJavascript(bootstrapScript, null)
            }
        }
    }

    override fun onWebViewDestroyed(tabId: String, view: WebView) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            docStartHandles.remove(tabId)?.let { runCatching { it.remove() } }
        } else {
            mainHandler.post {
                docStartHandles.remove(tabId)?.let { runCatching { it.remove() } }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 32
        const val DEFAULT_REVOKE_DELAY_MS: Long = 30_000L
        const val DEFAULT_MAX_BYTES: Long = 20L * 1024L * 1024L
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 32L * 1024L * 1024L

        private val json = Json { ignoreUnknownKeys = true }

        /** 生成幂等的 document-start 捕获脚本（纯字符串，便于 JVM 单测校验）。 */
        fun captureBootstrapScript(
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
            revokeDelayMs: Long = DEFAULT_REVOKE_DELAY_MS,
            maxBlobBytes: Long = DEFAULT_MAX_BYTES,
            maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        ): String {
            require(maxEntries > 0) { "maxEntries must be positive: $maxEntries" }
            require(revokeDelayMs >= 0L) { "revokeDelayMs must be non-negative: $revokeDelayMs" }
            require(maxBlobBytes > 0L) { "maxBlobBytes must be positive: $maxBlobBytes" }
            require(maxTotalBytes > 0L) { "maxTotalBytes must be positive: $maxTotalBytes" }
            return """
                (function() {
                  if (window.__taixuBlobCaptureInstalled) return;
                  window.__taixuBlobCaptureInstalled = true;
                  var MAX_ENTRIES = $maxEntries;
                  var MAX_BLOB_BYTES = $maxBlobBytes;
                  var MAX_TOTAL_BYTES = $maxTotalBytes;
                  var REVOKE_DELAY_MS = $revokeDelayMs;
                  var store = new Map();
                  var sizes = new Map();
                  var timers = new Map();
                  var pendingReads = new Map();
                  var totalBytes = 0;
                  var origCreate = URL.createObjectURL.bind(URL);
                  var origRevoke = URL.revokeObjectURL.bind(URL);

                  function dropEntry(url, shouldRevoke) {
                    var sz = sizes.get(url) || 0;
                    sizes.delete(url);
                    store.delete(url);
                    totalBytes = Math.max(0, totalBytes - sz);
                    var t = timers.get(url);
                    if (t !== undefined) {
                      clearTimeout(t);
                      timers.delete(url);
                      if (shouldRevoke) { try { origRevoke(url); } catch (_) {} }
                    }
                  }

                  function evictIfNeeded() {
                    while (store.size > MAX_ENTRIES || totalBytes > MAX_TOTAL_BYTES) {
                      var oldest = store.keys().next().value;
                      if (oldest === undefined) break;
                      dropEntry(oldest, true);
                    }
                  }

                  URL.createObjectURL = function(obj) {
                    var url = origCreate(obj);
                    if (obj && typeof obj === 'object' && typeof obj.size === 'number' &&
                        obj.size >= 0 && obj.size <= MAX_BLOB_BYTES && obj.size <= MAX_TOTAL_BYTES) {
                      store.set(url, obj);
                      sizes.set(url, obj.size);
                      totalBytes += obj.size;
                      evictIfNeeded();
                    }
                    return url;
                  };

                  URL.revokeObjectURL = function(url) {
                    if (!store.has(url)) { origRevoke(url); return; }
                    if (timers.has(url)) return;
                    var timer = setTimeout(function() {
                      timers.delete(url);
                      dropEntry(url, false);
                      try { origRevoke(url); } catch (_) {}
                    }, REVOKE_DELAY_MS);
                    timers.set(url, timer);
                  };

                  // WebView.evaluateJavascript 不会 await Promise，故提供 start/poll 两步同步 JSON 接口。
                  window.__taixuStartReadBlob = function(reqId, url, maxBytes) {
                    var id = String(reqId);
                    var limit = (typeof maxBytes === 'number' && maxBytes > 0) ? maxBytes : MAX_BLOB_BYTES;
                    var blob = store.get(url);
                    if (!blob) {
                      pendingReads.set(id, JSON.stringify({ ok: false, status: 'error', error: 'blob_not_found' }));
                      return 'error';
                    }
                    if (blob.size > limit) {
                      pendingReads.set(id, JSON.stringify({
                        ok: false, status: 'error', error: 'blob_too_large', size: blob.size, mimeType: blob.type || ''
                      }));
                      return 'error';
                    }
                    while (pendingReads.size >= MAX_ENTRIES) {
                      var oldReq = pendingReads.keys().next().value;
                      if (oldReq === undefined) break;
                      pendingReads.delete(oldReq);
                    }
                    pendingReads.set(id, JSON.stringify({ ok: false, status: 'pending' }));
                    var reader = new FileReader();
                    reader.onload = function() {
                      var dataUrl = String(reader.result || '');
                      var comma = dataUrl.indexOf(',');
                      var b64 = comma >= 0 ? dataUrl.slice(comma + 1) : '';
                      pendingReads.set(id, JSON.stringify({
                        ok: true, status: 'done', mimeType: blob.type || 'application/octet-stream', size: blob.size, base64: b64
                      }));
                    };
                    reader.onerror = function() {
                      pendingReads.set(id, JSON.stringify({ ok: false, status: 'error', error: 'blob_read_failed', size: blob.size }));
                    };
                    reader.readAsDataURL(blob);
                    return 'pending';
                  };

                  window.__taixuPollReadBlob = function(reqId) {
                    var id = String(reqId);
                    var payload = pendingReads.get(id);
                    if (!payload) return JSON.stringify({ ok: false, status: 'error', error: 'read_not_found' });
                    if (payload.indexOf('"status":"pending"') < 0) pendingReads.delete(id);
                    return payload;
                  };
                })();
            """.trimIndent()
        }

        /** 生成调用 `window.__taixuStartReadBlob` 的 JS 表达式（安全转义参数）。 */
        fun startReadBlobExpression(
            reqId: String,
            url: String,
            maxBytes: Long = DEFAULT_MAX_BYTES,
        ): String {
            val escapedId = JsonPrimitive(reqId).toString()
            val escapedUrl = JsonPrimitive(url).toString()
            return "(typeof window.__taixuStartReadBlob === 'function' ? window.__taixuStartReadBlob($escapedId, $escapedUrl, $maxBytes) : 'not_installed')"
        }

        /** 生成调用 `window.__taixuPollReadBlob` 的同步 JSON JS 表达式。 */
        fun pollReadBlobExpression(reqId: String): String {
            val escapedId = JsonPrimitive(reqId).toString()
            return "(typeof window.__taixuPollReadBlob === 'function' ? window.__taixuPollReadBlob($escapedId) : JSON.stringify({ok:false,status:'error',error:'capture_not_installed'}))"
        }

        /** 兼容旧调用方：生成启动读取表达式（默认 reqId=`default`）。 */
        fun readBlobExpression(
            url: String,
            maxBytes: Long = DEFAULT_MAX_BYTES,
        ): String = startReadBlobExpression("default", url, maxBytes)

        /** 解析 `window.__taixuPollReadBlob` 返回的 JSON 字符串（兼容 WebView evaluateJavascript 外层引号）。 */
        fun parseBlobPayload(rawJson: String): BlobReadResult {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty() || trimmed == "null") {
                return BlobReadResult(ok = false, status = "error", error = "empty_payload")
            }
            val unwrapped = runCatching {
                val el = json.parseToJsonElement(trimmed)
                if (el is JsonPrimitive && el.isString) el.content else trimmed
            }.getOrDefault(trimmed)
            return runCatching {
                val obj = json.parseToJsonElement(unwrapped).jsonObject
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                val status = obj["status"]?.jsonPrimitive?.contentOrNull ?: if (ok) "done" else "error"
                BlobReadResult(
                    ok = ok,
                    status = status,
                    mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "",
                    size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                    base64 = obj["base64"]?.jsonPrimitive?.contentOrNull,
                    error = obj["error"]?.jsonPrimitive?.contentOrNull,
                )
            }.getOrElse { err ->
                BlobReadResult(ok = false, status = "error", error = "invalid_payload:${err.message}")
            }
        }
    }
}
