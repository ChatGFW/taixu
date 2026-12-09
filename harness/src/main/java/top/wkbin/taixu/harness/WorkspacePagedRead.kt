package top.wkbin.taixu.harness

import java.io.File
import top.wkbin.taixu.harness.effects.safePrefixEnd
import top.wkbin.taixu.runtime.environment.HashlineAnchors

internal const val DEFAULT_PAGED_MAX_LINE_CHARS = 4_096

/**
 * 有界流式行分页读取：
 * - 仅按 `\n` 切行（末尾 `\n` 不计入额外空段），保留行中孤立 `\r`、仅剥除行尾单个 `\r`；
 * - 对窗口内超长行以有界缓冲截断并避免在 UTF-16 代理对中间切断（移植自 `read-line-surrogate` /
 *   `read-line-cr-truncation`），同时维持与 [HashlineAnchors.lineHash] 逐字节一致的全行 FNV-1a-16 哈希。
 */
internal fun readWorkspacePagedLines(
    file: File,
    displayPath: String,
    offset: Int,
    limit: Int,
    maxLimit: Int,
    anchors: Boolean,
    maxLineChars: Int = DEFAULT_PAGED_MAX_LINE_CHARS,
): String {
    val effectiveLimit = limit.coerceIn(1, maxLimit)
    val requestedStart = (offset - 1).coerceAtLeast(0)
    val effectiveMaxLineChars = maxLineChars.coerceAtLeast(1)
    val selected = ArrayList<String>(effectiveLimit)
    var totalLines = 0
    var hasPendingLine = false
    val collector = BoundedPagedLineCollector(effectiveMaxLineChars)
    file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
        val buf = CharArray(8192)
        while (true) {
            val read = reader.read(buf)
            if (read < 0) break
            for (i in 0 until read) {
                val ch = buf[i]
                if (ch == '\n') {
                    if (totalLines >= requestedStart && selected.size < effectiveLimit) {
                        selected += collector.finishLine(totalLines + 1, anchors)
                    } else {
                        collector.reset()
                    }
                    totalLines++
                    hasPendingLine = false
                } else {
                    hasPendingLine = true
                    if (totalLines >= requestedStart && selected.size < effectiveLimit) {
                        collector.append(ch)
                    }
                }
            }
        }
    }
    if (hasPendingLine) {
        if (totalLines >= requestedStart && selected.size < effectiveLimit) {
            selected += collector.finishLine(totalLines + 1, anchors)
        }
        totalLines++
    }
    val start = requestedStart.coerceAtMost(totalLines)
    val end = start + selected.size
    val header = HashlineAnchors.rangeHeader(displayPath, totalLines, start + 1, end, end < totalLines)
    return header + selected.joinToString("\n")
}

private class BoundedPagedLineCollector(private val maxLineChars: Int) {
    private val prefixCap = maxLineChars + 2
    private val prefix = StringBuilder()
    private var normalizedLength = 0
    private var pendingCr = false
    private var pendingHighSurrogate: Char? = null
    private var hash = 0x811c9dc5u

    fun append(ch: Char) {
        if (pendingCr) {
            emitNormalized('\r')
            pendingCr = false
        }
        if (ch == '\r') {
            pendingCr = true
        } else {
            emitNormalized(ch)
        }
    }

    fun finishLine(lineNumber: Int, anchors: Boolean): String {
        // 行尾最多剥除一个 '\r'，与 HashlineAnchors.normalizeLine 保持一致
        pendingCr = false
        pendingHighSurrogate?.let {
            hashByte(0x3F)
            pendingHighSurrogate = null
        }
        val rawPrefix = prefix.toString()
        val display = if (normalizedLength <= maxLineChars) {
            rawPrefix
        } else {
            val cut = safePrefixEnd(rawPrefix, maxLineChars)
            "${rawPrefix.substring(0, cut)}... (line truncated to $maxLineChars chars)"
        }
        val hexHash = (hash and 0xFFu).toString(16).padStart(2, '0')
        reset()
        return if (anchors) "$lineNumber:$hexHash|$display" else display
    }

    fun reset() {
        prefix.setLength(0)
        normalizedLength = 0
        pendingCr = false
        pendingHighSurrogate = null
        hash = 0x811c9dc5u
    }

    private fun emitNormalized(ch: Char) {
        normalizedLength++
        if (prefix.length < prefixCap) prefix.append(ch)
        feedUtf8Hash(ch)
    }

    private fun feedUtf8Hash(ch: Char) {
        val prevHigh = pendingHighSurrogate
        if (prevHigh != null) {
            pendingHighSurrogate = null
            if (Character.isLowSurrogate(ch)) {
                val cp = Character.toCodePoint(prevHigh, ch)
                hashByte(0xF0 or (cp shr 18))
                hashByte(0x80 or ((cp shr 12) and 0x3F))
                hashByte(0x80 or ((cp shr 6) and 0x3F))
                hashByte(0x80 or (cp and 0x3F))
                return
            }
            hashByte(0x3F)
        }
        when {
            Character.isHighSurrogate(ch) -> pendingHighSurrogate = ch
            Character.isLowSurrogate(ch) -> hashByte(0x3F)
            ch.code < 0x80 -> hashByte(ch.code)
            ch.code < 0x800 -> {
                hashByte(0xC0 or (ch.code shr 6))
                hashByte(0x80 or (ch.code and 0x3F))
            }
            else -> {
                hashByte(0xE0 or (ch.code shr 12))
                hashByte(0x80 or ((ch.code shr 6) and 0x3F))
                hashByte(0x80 or (ch.code and 0x3F))
            }
        }
    }

    private fun hashByte(byte: Int) {
        hash = hash xor byte.toUByte().toUInt()
        hash *= 0x01000193u
    }
}
