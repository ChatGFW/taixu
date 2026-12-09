package top.wkbin.taixu.harness.text

import kotlin.text.Charsets.UTF_8

/**
 * 文件引用候选排序与会话兜底标题生成（净室移植自 dsh-Go `file-reference-*` / `session-title-*`）：
 *
 * - 通过 `lastIndexOf('/') + 1` 原地检索 basename，零子串分配区分全名精确匹配 / 前缀匹配 / 文件名包含 / 路径包含；
 * - 默认过滤 `.git`、`.env` 等隐藏点号路径，仅在用户查询显式以 `.` 或包含 `/.` 开头时展示；
 * - 生成兜底会话标题时限制最大词数与 UTF-8 字节预算，绝不截断 UTF-16 代理对或多字节字符。
 */
data class FileCandidate(
    val path: String,
    val isDirectory: Boolean = false,
)

object FileReferenceRanker {
    private const val SCORE_BASENAME_EXACT = 1_000
    private const val SCORE_BASENAME_PREFIX = 900
    private const val SCORE_BASENAME_CONTAINS = 700
    private const val SCORE_PATH_CONTAINS = 400
    private const val BONUS_DIRECTORY = 10

    fun isVisibleForQuery(path: String, query: String): Boolean {
        val q = query.trim()
        if (q.startsWith(".") || q.contains("/.")) return true
        return !path.startsWith(".") && !path.contains("/.")
    }

    fun score(candidate: FileCandidate, query: String): Int {
        val needle = query.trim()
        if (needle.isEmpty()) return 0
        val path = candidate.path
        val dirBonus = if (candidate.isDirectory) BONUS_DIRECTORY else 0
        val nameStart = path.lastIndexOf('/') + 1
        val matchInName = path.indexOf(needle, startIndex = nameStart, ignoreCase = true)
        if (matchInName == nameStart) {
            val baseScore = if (nameStart + needle.length == path.length) {
                SCORE_BASENAME_EXACT
            } else {
                SCORE_BASENAME_PREFIX
            }
            return baseScore + dirBonus
        }
        if (matchInName > nameStart) {
            return SCORE_BASENAME_CONTAINS + dirBonus
        }
        return if (path.indexOf(needle, ignoreCase = true) >= 0) SCORE_PATH_CONTAINS + dirBonus else 0
    }

    fun rank(
        candidates: List<FileCandidate>,
        query: String,
        maxResults: Int = 20,
    ): List<FileCandidate> {
        val limit = maxResults.coerceAtLeast(0)
        if (limit == 0) return emptyList()
        val needle = query.trim()
        if (needle.isEmpty()) {
            return candidates
                .asSequence()
                .filter { isVisibleForQuery(it.path, needle) }
                .take(limit)
                .toList()
        }
        return candidates
            .asSequence()
            .filter { isVisibleForQuery(it.path, needle) }
            .mapNotNull { item ->
                val s = score(item, needle)
                if (s > 0) ScoredCandidate(item, s) else null
            }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.score }
                    .thenBy { it.item.path.length }
                    .thenBy { it.item.path },
            )
            .take(limit)
            .map { it.item }
            .toList()
    }

    fun fallbackSessionTitle(
        input: String,
        maxWords: Int = 8,
        maxUtf8Bytes: Int = 60,
    ): String {
        require(maxWords > 0) { "maxWords must be positive" }
        require(maxUtf8Bytes > 0) { "maxUtf8Bytes must be positive" }
        val words = ArrayList<String>(minOf(maxWords, 16))
        val token = StringBuilder()
        for (ch in input) {
            if (ch.isWhitespace()) {
                if (token.isNotEmpty()) {
                    words += token.toString()
                    token.setLength(0)
                    if (words.size >= maxWords) break
                }
            } else {
                token.append(ch)
            }
        }
        if (token.isNotEmpty() && words.size < maxWords) {
            words += token.toString()
        }
        if (words.isEmpty()) return ""
        return truncateUtf8CodePointSafe(words.joinToString(" "), maxUtf8Bytes).trimEnd()
    }

    private fun truncateUtf8CodePointSafe(text: String, maxBytes: Int): String {
        val out = StringBuilder(minOf(text.length, maxBytes))
        var usedBytes = 0
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val bytesNeeded = text.substring(i, i + charCount).toByteArray(UTF_8).size
            if (usedBytes + bytesNeeded > maxBytes) break
            out.append(text, i, i + charCount)
            usedBytes += bytesNeeded
            i += charCount
        }
        return out.toString()
    }

    private data class ScoredCandidate(val item: FileCandidate, val score: Int)
}
