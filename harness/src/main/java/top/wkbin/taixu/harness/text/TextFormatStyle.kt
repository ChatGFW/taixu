package top.wkbin.taixu.harness.text

/**
 * 文本行尾风格与 UTF-8 BOM 识别与无损恢复工具（净室移植自 dsh-Go `fs-text-bom` / `fs-line-style`）。
 *
 * - 当首行超过 4096 字符且样本内不含 `\n` 时，继续向后定位首个 `\n` 判断是否属于 `\r\n` 文件；
 * - 读写分离剥离前导 UTF-8 BOM（`\uFEFF`），在回写时按原样恢复而不影响第一行正则或精确匹配。
 */
enum class LineEndingStyle {
    LF,
    CRLF,
}

data class TextFormatMetadata(
    val hasBom: Boolean,
    val lineEndings: LineEndingStyle,
)

object TextFormatStyle {
    const val UTF8_BOM: Char = '\uFEFF'

    fun detectLineEndings(raw: String, sampleChars: Int = 4096): LineEndingStyle {
        val sampleEnd = minOf(raw.length, sampleChars)
        var totalLf = 0
        var crlfCount = 0
        for (i in 0 until sampleEnd) {
            if (raw[i] == '\n') {
                totalLf++
                if (i > 0 && raw[i - 1] == '\r') crlfCount++
            }
        }
        if (totalLf == 0) {
            val firstLf = raw.indexOf('\n', sampleEnd)
            return if (firstLf > 0 && raw[firstLf - 1] == '\r') {
                LineEndingStyle.CRLF
            } else {
                LineEndingStyle.LF
            }
        }
        val bareLfCount = totalLf - crlfCount
        return if (crlfCount > bareLfCount) LineEndingStyle.CRLF else LineEndingStyle.LF
    }

    fun extractForEdit(raw: String): Pair<TextFormatMetadata, String> {
        val hasBom = raw.startsWith(UTF8_BOM)
        val body = if (hasBom) raw.substring(1) else raw
        return TextFormatMetadata(hasBom = hasBom, lineEndings = detectLineEndings(body)) to body
    }

    fun restoreFileText(edited: String, metadata: TextFormatMetadata): String {
        val normalized = if (metadata.lineEndings == LineEndingStyle.CRLF) {
            edited.replace("\r\n", "\n").replace("\n", "\r\n")
        } else {
            edited
        }
        return if (metadata.hasBom) "$UTF8_BOM$normalized" else normalized
    }
}
