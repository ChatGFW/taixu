package top.wkbin.taixu.core.markdown

/**
 * 纯 Kotlin LaTeX 定界符归一化与行内公式扫描器（零 Android 依赖）。
 *
 * 1. `normalize(source)` 在块级解析前仅把独占行的 `\[...\]` 等长替换为 `$$...$$`，
 *    保留公式内反斜杠与下划线，跳过代码围栏、行内反引号与转义方括号（如 `arr\[0\]`）；
 *    行内 `\(...\)` 原样保留并在 `findInlineMath` 中按 `displayStyle = false` 直接识别。
 * 2. `findInlineMath(text)` 识别行内 `$...$`、`$$...$$` 与 `\(...\)`，兼容紧贴中文字符与括号，
 *    同时排除孤立货币符号（如 `$4 和 $x$`、`价格$5，公式$\alpha$`、`$100-$200`）与含反引号跨段。
 */
object TexMathDelimiters {

    private val CURRENCY_LEADING_REGEX = Regex("^\\d+(?:[.,]\\d+)?[\\s\\u3001\\u3002\\uFF0C\\uFF1B\\uFF1A\\u4E00-\\u9FFF]")
    private val MATH_OPERATOR_REGEX = Regex("[\\\\^_=+*/<>]")

    data class InlineMathToken(
        val start: Int,
        val end: Int,
        val latex: String,
        val displayStyle: Boolean,
        val rawSource: String,
    )

    fun normalize(source: String): String {
        if ("\\[" !in source) return source
        val output = StringBuilder(source)
        var fence: String? = null
        var lineStart = 0
        var index = 0
        while (index < source.length) {
            val char = source[index]
            if (char == '\n') {
                index += 1
                lineStart = index
                continue
            }
            if (index == lineStart) {
                val lineEnd = source.indexOf('\n', index).let { if (it < 0) source.length else it }
                val marker = fenceMarker(source.substring(index, lineEnd))
                val open = fence
                if (open == null && marker != null) {
                    fence = marker
                } else if (open != null && marker != null && marker.first() == open.first() &&
                    marker.length >= open.length && source.substring(index, lineEnd).trim() == marker
                ) {
                    fence = null
                    index = lineEnd
                    continue
                }
                if (fence != null) {
                    index = lineEnd
                    continue
                }
            }
            when {
                char == '`' -> {
                    val run = source.runLength(index, '`')
                    index = codeSpanEnd(source, index + run, run) ?: (index + run)
                }
                char == '\\' && source.getOrNull(index + 1) == '[' && source.isLineStart(lineStart, index) -> {
                    val close = findClose(source, index + 2, ']', allowBlankLines = true)
                        ?.takeIf { source.isLineEnd(it + 2) }
                    if (close == null) {
                        index += 2
                    } else {
                        output.replaceDelimiters(index, close)
                        index = close + 2
                    }
                }
                char == '\\' -> index += 2
                else -> index += 1
            }
        }
        return output.toString()
    }

    fun findInlineMath(text: String): List<InlineMathToken> {
        if ('$' !in text && "\\(" !in text) return emptyList()
        val tokens = mutableListOf<InlineMathToken>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < n && text[i + 1] == '(' -> {
                    val close = findClose(text, i + 2, ')', allowBlankLines = false)
                    if (close != null) {
                        val latex = text.substring(i + 2, close)
                        if (latex.isNotBlank()) {
                            tokens += InlineMathToken(
                                start = i,
                                end = close + 2,
                                latex = latex,
                                displayStyle = false,
                                rawSource = text.substring(i, close + 2),
                            )
                            i = close + 2
                            continue
                        }
                    }
                    i += 2
                }
                c == '\\' && i + 1 < n -> i += 2
                c == '`' -> {
                    val run = text.runLength(i, '`')
                    i = codeSpanEnd(text, i + run, run) ?: (i + run)
                }
                c == '[' -> {
                    val link = inlineMarkdownLinkRegex.matchAt(text, i)
                    if (link != null) {
                        i = link.range.last + 1
                    } else {
                        i += 1
                    }
                }
                c == '$' && i + 1 < n && text[i + 1] == '$' -> {
                    val close = findClosingDoubleDollar(text, i + 2)
                    if (close != -1) {
                        val latex = text.substring(i + 2, close)
                        if (latex.isNotBlank()) {
                            tokens += InlineMathToken(
                                start = i,
                                end = close + 2,
                                latex = latex,
                                displayStyle = true,
                                rawSource = text.substring(i, close + 2),
                            )
                            i = close + 2
                            continue
                        }
                    }
                    i += 2
                }
                c == '$' && canOpenSingleDollar(text, i) -> {
                    val close = findClosingSingleDollar(text, i + 1)
                    if (close != -1) {
                        val latex = text.substring(i + 1, close)
                        if (latex.isNotBlank()) {
                            tokens += InlineMathToken(
                                start = i,
                                end = close + 1,
                                latex = latex,
                                displayStyle = false,
                                rawSource = text.substring(i, close + 1),
                            )
                            i = close + 1
                            continue
                        }
                    }
                    i += 1
                }
                else -> i += 1
            }
        }
        return tokens
    }

    private fun findClosingDoubleDollar(text: String, from: Int): Int {
        var i = from
        while (i + 1 < text.length) {
            if (text[i] == '\\') {
                i += 2
                continue
            }
            if (text[i] == '$' && text[i + 1] == '$') {
                return if (text.substring(from, i).isNotBlank()) i else -1
            }
            i += 1
        }
        return -1
    }

    private fun findClosingSingleDollar(text: String, from: Int): Int {
        var i = from
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '\r' || c == '`') return -1
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == '$') {
                if (i + 1 < text.length && text[i + 1] == '$') return -1
                if (!canCloseSingleDollar(text, i)) return -1
                val inner = text.substring(from, i)
                if (inner.isBlank() || isLikelyCurrencyText(inner)) return -1
                return i
            }
            i += 1
        }
        return -1
    }

    private fun isLikelyCurrencyText(inner: String): Boolean =
        CURRENCY_LEADING_REGEX.containsMatchIn(inner) && !MATH_OPERATOR_REGEX.containsMatchIn(inner)

    private fun canOpenSingleDollar(text: String, index: Int): Boolean {
        val prev = text.getOrNull(index - 1)
        val next = text.getOrNull(index + 1) ?: return false
        if (next.isWhitespace()) return false
        return prev == null || !prev.isAsciiWordOrDollar()
    }

    private fun canCloseSingleDollar(text: String, index: Int): Boolean {
        val prev = text.getOrNull(index - 1) ?: return false
        val next = text.getOrNull(index + 1)
        if (prev.isWhitespace()) return false
        return next == null || !next.isAsciiWordOrDollar()
    }

    private fun Char.isAsciiWordOrDollar(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_' || this == '$'

    private fun findClose(source: String, from: Int, closer: Char, allowBlankLines: Boolean): Int? {
        var index = from
        while (index < source.length - 1) {
            when {
                source[index] == '\n' -> {
                    if (!allowBlankLines && source.isBlankLineAfter(index)) return null
                    val nextLineStart = index + 1
                    val nextLineEnd = source.indexOf('\n', nextLineStart).let { if (it < 0) source.length else it }
                    if (fenceMarker(source.substring(nextLineStart, nextLineEnd)) != null) return null
                    index += 1
                }
                source[index] == '\\' && source[index + 1] == closer ->
                    return index.takeIf { source.substring(from, index).isNotBlank() }
                source[index] == '\\' -> index += 2
                else -> index += 1
            }
        }
        return null
    }

    private fun codeSpanEnd(source: String, from: Int, run: Int): Int? {
        var index = from
        while (index < source.length) {
            when {
                source[index] == '\n' && source.isBlankLineAfter(index) -> return null
                source[index] == '`' -> {
                    val length = source.runLength(index, '`')
                    if (length == run) return index + length
                    index += length
                }
                else -> index += 1
            }
        }
        return null
    }

    private fun StringBuilder.replaceDelimiters(open: Int, close: Int) {
        replace(open, open + 2, "$$")
        replace(close, close + 2, "$$")
    }

    private fun fenceMarker(line: String): String? {
        val trimmed = line.trimStart(' ')
        if (line.length - trimmed.length > 3) return null
        val char = trimmed.firstOrNull()?.takeIf { it == '`' || it == '~' } ?: return null
        val run = trimmed.runLength(0, char)
        return if (run >= 3) char.toString().repeat(run) else null
    }

    private fun String.runLength(start: Int, char: Char): Int {
        var end = start
        while (end < length && this[end] == char) end += 1
        return end - start
    }

    private fun String.isLineStart(lineStart: Int, index: Int): Boolean =
        substring(lineStart, index).isBlank()

    private fun String.isLineEnd(index: Int): Boolean {
        val lineEnd = indexOf('\n', index).let { if (it < 0) length else it }
        return substring(index, lineEnd).isBlank()
    }

    private fun String.isBlankLineAfter(newline: Int): Boolean {
        val nextEnd = indexOf('\n', newline + 1).let { if (it < 0) length else it }
        return substring(newline + 1, nextEnd).isBlank()
    }
}
