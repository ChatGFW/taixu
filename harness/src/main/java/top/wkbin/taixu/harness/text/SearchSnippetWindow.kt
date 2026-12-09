package top.wkbin.taixu.harness.text

/**
 * 命中锚定搜索摘要窗口器（净室移植自 dsh-Go `search-snippet-window`）。
 *
 * - 将连续空白折叠为单空格并去除首尾空白；
 * - 按精确码点边界而非拆半的 UTF-16 代理对裁剪固定宽度窗口，把首个命中点置于窗口前约 1/3 处；
 * - 同时提供面向原文偏移量（如 `WorkspaceTextSearch` 的 redact 后文本）的代理对安全切片 [excerptAround]。
 */
object SearchSnippetWindow {

    fun extract(
        text: String,
        query: String? = null,
        maxChars: Int = 240,
    ): String {
        if (maxChars <= 0) return ""
        val clean = collapseWhitespace(text)
        if (clean.isEmpty()) return ""

        val cpStarts = codePointStartOffsets(clean)
        val totalCps = cpStarts.size
        if (totalCps <= maxChars) return clean
        if (maxChars == 1) return "…"

        val needle = query?.let(::collapseWhitespace)?.takeIf { it.isNotEmpty() }
        val matchCharIdx = needle?.let { clean.indexOf(it, ignoreCase = true) }?.takeIf { it >= 0 } ?: 0
        val matchedCp = cpIndexAtCharOffset(cpStarts, matchCharIdx).coerceIn(0, totalCps - 1)

        var startCp = maxOf(0, matchedCp - maxChars / 3)
        val prefix = if (startCp > 0) "…" else ""
        var suffix = "…"
        var contentCps = maxChars - prefix.length - suffix.length
        if (contentCps < 1) {
            startCp = matchedCp
            suffix = ""
            contentCps = maxChars - prefix.length
        } else if (matchedCp >= startCp + contentCps) {
            startCp = matchedCp - contentCps + 1
        }
        var endCp = minOf(totalCps, startCp + contentCps)
        if (endCp == totalCps) {
            suffix = ""
            contentCps = maxChars - prefix.length
            startCp = maxOf(0, endCp - contentCps)
        }
        endCp = minOf(totalCps, startCp + contentCps)

        val charStart = cpStarts[startCp]
        val charEnd = if (endCp >= totalCps) clean.length else cpStarts[endCp]
        return prefix + clean.substring(charStart, charEnd) + suffix
    }

    fun excerptAround(
        text: String,
        matchOffset: Int,
        contextBefore: Int = 80,
        maxChars: Int = 400,
    ): String {
        if (text.isEmpty() || maxChars <= 0) return ""
        var start = (matchOffset - contextBefore.coerceAtLeast(0)).coerceIn(0, text.length)
        if (start in 1 until text.length && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) {
            start++
        }
        var end = (start + maxChars).coerceIn(start, text.length)
        if (end in (start + 1) until text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
            end--
        }
        return text.substring(start, end)
    }

    private fun collapseWhitespace(text: String): String {
        val sb = StringBuilder(minOf(text.length, 4096))
        var prevSpace = false
        for (ch in text) {
            if (ch.isWhitespace()) {
                if (sb.isNotEmpty() && !prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
            } else {
                sb.append(ch)
                prevSpace = false
            }
        }
        if (prevSpace && sb.isNotEmpty()) sb.setLength(sb.length - 1)
        return sb.toString()
    }

    private fun codePointStartOffsets(text: String): IntArray {
        val starts = IntArray(text.length)
        var count = 0
        var i = 0
        while (i < text.length) {
            starts[count++] = i
            i += if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        }
        return if (count == starts.size) starts else starts.copyOf(count)
    }

    private fun cpIndexAtCharOffset(cpStarts: IntArray, charOffset: Int): Int {
        var lo = 0
        var hi = cpStarts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = cpStarts[mid]
            when {
                v == charOffset -> return mid
                v < charOffset -> lo = mid + 1
                else -> hi = mid - 1
            }
        }
        return maxOf(0, hi)
    }
}
