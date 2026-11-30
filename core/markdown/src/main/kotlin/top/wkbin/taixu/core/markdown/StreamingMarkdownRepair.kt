package top.wkbin.taixu.core.markdown

/**
 * 流式 Markdown 防闪烁修复器：仅修正末尾尚未闭合的块级/行内结构，
 * 避免模型逐字输出时在纯文本、标题、表格、空代码块、原始 URL 与半截标签之间来回跳变。
 */
fun repairStreamingMarkdown(text: String): String {
    if (text.isEmpty()) return text
    return repairWithScan(text, BlockScan.of(text))
}

/**
 * 专门用于 [IncrementalMarkdown] 活动尾块（`tail`）的无前缀重扫修复入口。
 * 对非空完整正文末尾，已闭合的段落原样返回，不改变最终解析树。
 */
fun repairStreamingMarkdownTail(tail: String): String {
    if (tail.isEmpty()) return tail
    return repairWithScan(tail, BlockScan.of(tail))
}

/**
 * 带增量前缀扫描缓存的流式 Markdown 修复器。
 * 当调用方连续追加内容时，仅扫描新增行并结合当前最后一行重新评估尾部状态。
 */
class StreamingMarkdownRepair {
    private var previous: String = ""
    private var offset: Int = 0
    private var prefix: BlockScan = BlockScan()

    fun repair(text: String): String {
        if (!text.startsWith(previous)) {
            offset = 0
            prefix = BlockScan()
        }
        previous = text
        if (text.isEmpty()) return text
        while (true) {
            val end = text.indexOf('\n', offset)
            if (end == -1) break
            prefix.addLine(text.substring(offset, end), offset)
            offset = end + 1
        }
        val scan = prefix.copy()
        if (offset < text.length) {
            scan.addLine(text.substring(offset), offset)
        }
        if (scan.lastBlockStart > text.length) scan.lastBlockStart = text.length
        return repairWithScan(text, scan)
    }
}

private fun repairWithScan(text: String, scan: BlockScan): String {
    val openFence = scan.openFenceLine
    if (openFence != null) {
        // 代码围栏首行尚未输入换行时先隐藏，避免语言标签随打字逐帧闪烁。
        return if (text.indexOf('\n', openFence) == -1) {
            text.substring(0, openFence).trimEnd()
        } else {
            text
        }
    }
    val start = scan.lastBlockStart.coerceAtMost(text.length)
    val originalTail = text.substring(start)
    var tail = originalTail
    val unfinishedTable = unfinishedTableAt(tail)
    if (unfinishedTable != -1) {
        tail = tail.substring(0, unfinishedTable).trimEnd()
    }
    tail = dropPartialLastLine(tail)
    tail = repairInline(tail)
    if (tail.isBlank()) return text.substring(0, start).trimEnd()
    if (tail == originalTail) return text
    return text.substring(0, start) + tail
}

private class BlockScan(
    var lastBlockStart: Int = 0,
    private var openFenceStart: Int? = null,
    private var fenceChar: Char? = null,
    private var fenceLength: Int = 0,
) {
    val openFenceLine: Int?
        get() = if (fenceChar == null) null else openFenceStart

    fun copy(): BlockScan = BlockScan(lastBlockStart, openFenceStart, fenceChar, fenceLength)

    fun addLine(rawLine: String, offset: Int) {
        val line = rawLine.trimEnd('\r')
        val activeChar = fenceChar
        if (activeChar != null) {
            val close = fenceCloseRegex.find(line)
            val marker = close?.groupValues?.getOrNull(1)
            if (marker != null && marker[0] == activeChar && marker.length >= fenceLength) {
                fenceChar = null
                fenceLength = 0
                openFenceStart = null
                lastBlockStart = offset + rawLine.length + 1
            }
            return
        }
        val open = fenceOpenRegex.find(line)
        if (open != null) {
            val marker = open.groupValues[1]
            // CommonMark 规定反引号围栏的 info string 不能包含反引号。
            val info = line.substring(open.range.last + 1)
            if (marker[0] != '`' || !info.contains('`')) {
                fenceChar = marker[0]
                fenceLength = marker.length
                openFenceStart = offset
                return
            }
        }
        if (line.isBlank() || !nonQuoteTextRegex.containsMatchIn(line)) {
            lastBlockStart = offset + rawLine.length + 1
        }
    }

    companion object {
        private val nonQuoteTextRegex = Regex("""[^\s>]""")
        private val fenceOpenRegex = Regex("""^[ \t]*(?:>[ \t]?)*[ \t]*(`{3,})""")
        private val fenceCloseRegex = Regex("""^[ \t]*(?:>[ \t]?)*[ \t]*(`{3,})[ \t]*$""")

        fun of(text: String): BlockScan {
            val scan = BlockScan()
            var offset = 0
            val lines = text.split('\n').toMutableList()
            if (lines.size > 1 && lines.last().isEmpty()) {
                lines.removeAt(lines.lastIndex)
            }
            for (line in lines) {
                scan.addLine(line, offset)
                offset += line.length + 1
            }
            if (scan.lastBlockStart > text.length) scan.lastBlockStart = text.length
            return scan
        }
    }
}

private val tableRowRegex = Regex("""^[ \t]*(?:>[ \t]?)*[ \t]*\|""")
private val delimiterInProgressRegex = Regex("""^[ \t]*(?:>[ \t]?)*[ \t]*[:-]""")
private val delimiterCellRegex = Regex("""^\s*:?-+:?\s*$""")

private fun unfinishedTableAt(tail: String): Int {
    if (!tail.contains('|')) return -1
    val lines = tail.trimEnd('\n', '\r').split('\n')
    var first = lines.size
    while (first > 0 && tableRowRegex.containsMatchIn(lines[first - 1])) {
        first -= 1
    }
    if (first == lines.size && first > 0 && delimiterInProgressRegex.containsMatchIn(lines.last())) {
        first -= 1
        while (first > 0 && tableRowRegex.containsMatchIn(lines[first - 1])) {
            first -= 1
        }
    }
    if (first >= lines.size || !tableRowRegex.containsMatchIn(lines[first])) return -1
    var offset = 0
    for (idx in 0 until first) {
        offset += lines[idx].length + 1
    }
    if (first + 1 >= lines.size) return offset
    val header = tableCells(lines[first])
    val delimiterRaw = lines[first + 1]
    val delimiter = tableCells(delimiterRaw)
    val delimiterIncomplete = first + 1 == lines.lastIndex &&
        !tail.endsWith('\n') &&
        !delimiterRaw.trimEnd().endsWith('|')
    if (header.isEmpty() || delimiterIncomplete || delimiter.size < 2 || delimiter.size < header.size ||
        !delimiter.all { delimiterCellRegex.matches(it) }
    ) {
        return offset
    }
    return -1
}

private fun tableCells(row: String): List<String> {
    var trimmed = row.trim().replaceFirst(Regex("""^(?:>[ \t]?)*"""), "").trim()
    if (trimmed.startsWith('|')) trimmed = trimmed.substring(1)
    if (trimmed.endsWith('|') && !trimmed.endsWith("""\|""")) trimmed = trimmed.dropLast(1)
    if (trimmed.isBlank()) return emptyList()
    return trimmed.split(Regex("""(?<!\\)\|"""))
}

private val partialLastLineRegex = Regex(
    """^[ \t]*(?:>[ \t]?)*[ \t]*(?:#{1,6}|[-*+]|\d{1,9}[.)]|=+|-{2}|_{1,2}|\*{2}|`{1,2}|~{1,2}|>|[$]{1,2})?[ \t]*$""",
)

private fun dropPartialLastLine(tail: String): String {
    val cut = tail.lastIndexOf('\n')
    val last = tail.substring(cut + 1)
    if (last.isEmpty() || !partialLastLineRegex.matches(last)) return tail
    return if (cut == -1) "" else tail.substring(0, cut)
}

private data class Opener(val marker: String, val at: Int)
private data class OpenLink(val labelStart: Int, val closeBracket: Int, val parenPos: Int)

private class InlineScan(private val text: String) {
    private val trimmedEnd: Int = text.trimEnd().length
    val openers = mutableListOf<Opener>()
    var openCodeAt: Int? = null
    var codeRun: Int = 0
    var openLink: OpenLink? = null
    var openImageAt: Int? = null
    var danglingAt: Int? = null
    private var opaqueEnd: Int = 0

    init {
        scan()
    }

    private fun scan() {
        val n = text.length
        val brackets = mutableListOf<Int>()
        var i = 0
        while (i < n) {
            val c = text[i]
            if (c == '\\' && i + 1 < n) {
                val next = text[i + 1]
                if (next == '(' || next == '[') {
                    val closer = if (next == '(') "\\)" else "\\]"
                    val close = text.indexOf(closer, i + 2)
                    if (close == -1) break
                    i = close + 2
                    opaqueEnd = i
                    continue
                }
                i += 2
                opaqueEnd = i
                continue
            }
            if (c == '$' && i + 1 < n && text[i + 1] == '$') {
                val close = text.indexOf("$$", i + 2)
                if (close == -1) break
                i = close + 2
                opaqueEnd = i
                continue
            }
            if (c == '`') {
                var run = 0
                while (i + run < n && text[i + run] == '`') run++
                val close = closingBacktickRun(text, i + run, run)
                if (close == -1) {
                    openCodeAt = i
                    codeRun = run
                    break
                }
                i = close + run
                opaqueEnd = i
                continue
            }
            if (c == '*' || c == '~') {
                i = handleDelimiterRun(i, c)
                continue
            }
            if (c == '[') {
                brackets.add(i)
            } else if (c == ']' && brackets.isNotEmpty()) {
                val label = brackets.removeAt(brackets.lastIndex)
                if (i + 1 < n && text[i + 1] == '(') {
                    val close = linkTargetEndRegex.find(text, i + 2)?.range?.first ?: -1
                    if (close == -1 || text[close] == '\n') {
                        if (label > 0 && text[label - 1] == '!') {
                            openImageAt = label - 1
                        } else {
                            openLink = OpenLink(labelStart = label, closeBracket = i, parenPos = i + 1)
                        }
                        break
                    }
                    i = close + 1
                    continue
                }
            }
            i++
        }
        for (b in brackets) {
            if (b > 0 && text[b - 1] == '!') {
                openImageAt = openImageAt?.let { minOf(it, b - 1) } ?: (b - 1)
            }
        }
    }

    private fun handleDelimiterRun(start: Int, ch: Char): Int {
        val n = text.length
        var run = 0
        while (start + run < n && text[start + run] == ch) run++
        val before = if (start == 0) '\n' else text[start - 1]
        val after = if (start + run < n) text[start + run] else '\n'
        val leftFlanking = !isSpaceChar(after) &&
            (!isPunctChar(after) || isSpaceChar(before) || isPunctChar(before) || isCjkIdeograph(before))
        val rightFlanking = !isSpaceChar(before) &&
            (!isPunctChar(before) || isSpaceChar(after) || isPunctChar(after) || isCjkIdeograph(after))
        val markers: List<String> = when {
            ch == '~' && run == 2 -> listOf("~~")
            ch == '~' -> emptyList()
            run == 1 -> listOf("*")
            run == 2 -> listOf("**")
            run == 3 -> listOf("**", "*")
            else -> emptyList()
        }
        var used = false
        for (marker in markers) {
            val openIdx = if (rightFlanking) openers.indexOfLast { it.marker == marker } else -1
            if (openIdx != -1) {
                openers.subList(openIdx, openers.size).clear()
                used = true
            } else if (leftFlanking) {
                val offset = if (marker.length < run && marker.length == 1) run - 1 else 0
                openers.add(Opener(marker, start + offset))
                used = true
            }
        }
        if (!used && start + run >= trimmedEnd) danglingAt = start
        return start + run
    }

    fun cutAt(): Int {
        var at = text.length
        danglingAt?.let { if (it < at) at = it }
        openImageAt?.let { if (it < at) at = it }
        openCodeAt?.let { code ->
            if (code < at && text.substring(code + codeRun).isBlank()) at = code
        }
        val scanLimit = minOf(openCodeAt ?: at, openLink?.parenPos ?: at, at)
        if (scanLimit > opaqueEnd) {
            val partialTag = partialTagRegex.find(text.substring(opaqueEnd, scanLimit))
            if (partialTag != null && opaqueEnd + partialTag.range.first < at) {
                at = opaqueEnd + partialTag.range.first
            }
        }
        for (opener in openers) {
            val afterOpener = opener.at + opener.marker.length
            if (opener.at < at && afterOpener <= at && text.substring(afterOpener, at).isBlank()) {
                at = opener.at
                break
            }
        }
        return at
    }

    companion object {
        private val linkTargetEndRegex = Regex("""[)\n]""")
        private val partialTagRegex = Regex("""<[A-Za-z/!][^<>\n]*$""")
    }
}

private val inlineRepairTriggerRegex = Regex("""[`*~\[<]""")

private fun repairInline(tail: String): String {
    if (!inlineRepairTriggerRegex.containsMatchIn(tail)) return tail
    var text = tail
    var scan = InlineScan(text)
    for (guard in 0 until 8) {
        val cut = scan.cutAt()
        if (cut >= text.length) break
        text = text.substring(0, cut).trimEnd()
        scan = InlineScan(text)
    }
    scan.openLink?.let { link ->
        // 链接目标尚未闭合时先展示可读锚文本，避免暴露半截 `](https://` 或产生无效死链。
        val label = text.substring(link.labelStart + 1, link.closeBracket)
        text = text.substring(0, link.labelStart) + label
    }
    if (scan.openCodeAt == null && scan.openers.isEmpty()) return text
    return buildString(text.length + 16) {
        append(text.trimEnd())
        if (scan.openCodeAt != null) repeat(scan.codeRun) { append('`') }
        for (opener in scan.openers.asReversed()) append(opener.marker)
    }
}

private fun closingBacktickRun(text: String, from: Int, run: Int): Int {
    var k = from
    while (true) {
        val close = text.indexOf('`', k)
        if (close == -1) return -1
        var len = 0
        while (close + len < text.length && text[close + len] == '`') len++
        if (len == run) return close
        k = close + len
    }
}

private fun isSpaceChar(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u00A0' || c == '\u3000'

private fun isCjkIdeograph(c: Char): Boolean =
    c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0x3040..0x30FF || c.code in 0xAC00..0xD7AF

private fun isPunctChar(c: Char): Boolean {
    val code = c.code
    return if (code < 0x80) code in 0x21..0x2F || code in 0x3A..0x40 || code in 0x5B..0x60 || code in 0x7B..0x7E
    else code in 0x3000..0x303F || code in 0xFF00..0xFF65 || code == 0x2014 || code == 0x2026
}
