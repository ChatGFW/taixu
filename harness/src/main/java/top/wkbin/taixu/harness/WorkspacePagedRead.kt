package top.wkbin.taixu.harness

import java.io.File
import top.wkbin.taixu.runtime.environment.HashlineAnchors

/**
 * 流式行分页读取：仅按 `\n` 切行（末尾 `\n` 不计入额外空段），保留行中孤立 `\r`、
 * 仅剥除行尾单个 `\r`，确保与 [HashlineAnchors.logicalLines] 及 [WorkspaceTextSearch] 的行号和哈希完全一致。
 */
internal fun readWorkspacePagedLines(
    file: File,
    displayPath: String,
    offset: Int,
    limit: Int,
    maxLimit: Int,
    anchors: Boolean,
): String {
    val effectiveLimit = limit.coerceIn(1, maxLimit)
    val requestedStart = (offset - 1).coerceAtLeast(0)
    val selected = ArrayList<String>(effectiveLimit)
    var totalLines = 0
    var hasPendingLine = false
    val lineBuf = StringBuilder()
    file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
        val buf = CharArray(8192)
        while (true) {
            val read = reader.read(buf)
            if (read < 0) break
            for (i in 0 until read) {
                val ch = buf[i]
                if (ch == '\n') {
                    if (totalLines >= requestedStart && selected.size < effectiveLimit) {
                        selected += lineBuf.toString()
                        lineBuf.setLength(0)
                    }
                    totalLines++
                    hasPendingLine = false
                } else {
                    hasPendingLine = true
                    if (totalLines >= requestedStart && selected.size < effectiveLimit) {
                        lineBuf.append(ch)
                    }
                }
            }
        }
    }
    if (hasPendingLine) {
        if (totalLines >= requestedStart && selected.size < effectiveLimit) {
            selected += lineBuf.toString()
        }
        totalLines++
    }
    val start = requestedStart.coerceAtMost(totalLines)
    val end = start + selected.size
    val header = HashlineAnchors.rangeHeader(displayPath, totalLines, start + 1, end, end < totalLines)
    val body = if (anchors) {
        HashlineAnchors.formatBody(selected, start + 1)
    } else {
        selected.joinToString("\n") { HashlineAnchors.normalizeLine(it) }
    }
    return header + body
}
