package top.wkbin.taixu.harness.webfetch

import java.util.LinkedHashMap
import java.util.UUID

internal data class WebDocumentSnapshot(
    val documentId: String,
    val url: String,
    val finalUrl: String,
    val title: String,
    val contentType: String,
    val format: String,
    val text: String,
    val sourceTruncated: Boolean,
    val fetchedAtMs: Long,
    val lastAccessedAtMs: Long = fetchedAtMs,
)

internal data class WebDocumentPage(
    val snapshot: WebDocumentSnapshot,
    val offsetChars: Int,
    val returnedChars: Int,
    val totalChars: Int,
    val nextOffsetChars: Int?,
    val hasMore: Boolean,
    val content: String,
)

/**
 * 运行期 `fetch_url` 分页快照缓存（按 `sessionId` 隔离、有界 LRU）：
 * - 单会话最多保留 [MAX_DOCS_PER_SESSION] 篇文档；
 * - 单篇最多保留 [MAX_CHARS_PER_DOC] 字符；
 * - 单会话总字符不超过 [MAX_TOTAL_CHARS_PER_SESSION]；
 * - 文档被淘汰或过期后，读取返回 null，由工具层返回 `WEB_DOCUMENT_EXPIRED`。
 */
class WebDocumentSnapshotStore(
    private val maxSessions: Int = MAX_SESSIONS,
    private val maxDocsPerSession: Int = MAX_DOCS_PER_SESSION,
    private val maxCharsPerDoc: Int = MAX_CHARS_PER_DOC,
    private val maxTotalCharsPerSession: Int = MAX_TOTAL_CHARS_PER_SESSION,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val sessions = object : LinkedHashMap<String, LinkedHashMap<String, WebDocumentSnapshot>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkedHashMap<String, WebDocumentSnapshot>>): Boolean =
            size > maxSessions
    }

    internal fun save(
        sessionId: String,
        url: String,
        finalUrl: String,
        title: String,
        contentType: String,
        format: String,
        rawText: String,
        sourceTruncated: Boolean,
        nowMs: Long = this.nowMs(),
    ): WebDocumentSnapshot {
        val clipped = if (rawText.length > maxCharsPerDoc) rawText.substring(0, maxCharsPerDoc) else rawText
        val truncated = sourceTruncated || rawText.length > maxCharsPerDoc
        val docId = "doc_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val snapshot = WebDocumentSnapshot(
            documentId = docId,
            url = url,
            finalUrl = finalUrl,
            title = title,
            contentType = contentType,
            format = format,
            text = clipped,
            sourceTruncated = truncated,
            fetchedAtMs = nowMs,
        )
        val key = sessionId.ifBlank { DEFAULT_SESSION_KEY }
        synchronized(sessions) {
            val bucket = sessions.getOrPut(key) { LinkedHashMap(8, 0.75f, true) }
            bucket[docId] = snapshot
            evictIfNeeded(bucket)
        }
        return snapshot
    }

    internal fun readPage(
        sessionId: String,
        documentId: String,
        offsetChars: Int,
        maxChars: Int,
    ): WebDocumentPage? {
        val key = sessionId.ifBlank { DEFAULT_SESSION_KEY }
        val now = nowMs()
        val snapshot = synchronized(sessions) {
            val bucket = sessions[key] ?: return@synchronized null
            val existing = bucket[documentId] ?: return@synchronized null
            if (ttlMs > 0L && now - existing.lastAccessedAtMs > ttlMs) {
                bucket.remove(documentId)
                return@synchronized null
            }
            existing.copy(lastAccessedAtMs = now).also { bucket[documentId] = it }
        } ?: return null
        val total = snapshot.text.length
        val start = offsetChars.coerceIn(0, total)
        val end = (start.toLong() + maxChars.coerceAtLeast(1)).coerceAtMost(total.toLong()).toInt()
        val hasMore = end < total
        return WebDocumentPage(
            snapshot = snapshot,
            offsetChars = start,
            returnedChars = end - start,
            totalChars = total,
            nextOffsetChars = if (hasMore) end else null,
            hasMore = hasMore,
            content = snapshot.text.substring(start, end),
        )
    }

    fun clearSession(sessionId: String) {
        val key = sessionId.ifBlank { DEFAULT_SESSION_KEY }
        synchronized(sessions) {
            sessions.remove(key)
        }
    }

    private fun evictIfNeeded(bucket: LinkedHashMap<String, WebDocumentSnapshot>) {
        while (bucket.size > maxDocsPerSession) {
            val eldestKey = bucket.entries.firstOrNull()?.key ?: break
            bucket.remove(eldestKey)
        }
        while (bucket.size > 1 && totalChars(bucket) > maxTotalCharsPerSession) {
            val eldestKey = bucket.entries.firstOrNull()?.key ?: break
            bucket.remove(eldestKey)
        }
    }

    private fun totalChars(bucket: Map<String, WebDocumentSnapshot>): Int =
        bucket.values.sumOf { it.text.length }

    companion object {
        const val DEFAULT_SESSION_KEY = "_default"
        const val MAX_SESSIONS = 16
        const val MAX_DOCS_PER_SESSION = 4
        const val MAX_CHARS_PER_DOC = 200_000
        const val MAX_TOTAL_CHARS_PER_SESSION = 600_000
        const val DEFAULT_TTL_MS = 120_000L
        const val ERROR_WEB_DOCUMENT_EXPIRED = "WEB_DOCUMENT_EXPIRED"
    }
}
