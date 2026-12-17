package top.wkbin.taixu.harness.webfetch

/** 纯 Kotlin HTML 正文与标题提取器：无 Android/DOM 依赖，便于纯 JVM 单测。 */
internal object HtmlTextExtractor {
    private val COMMENT_REGEX = Regex("<!--.*?-->", setOf(RegexOption.DOT_MATCHES_ALL))
    private val STRIP_BLOCK_REGEX = Regex(
        "<(script|style|noscript|svg|template|head)\\b[^>]*>.*?</\\1>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val TITLE_REGEX = Regex(
        "<title\\b[^>]*>(.*?)</title>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val HEADING_REGEX = Regex(
        "<h([1-6])\\b[^>]*>(.*?)</h\\1>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val LINK_REGEX = Regex(
        "<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val CODE_BLOCK_REGEX = Regex(
        "<pre\\b[^>]*>(.*?)</pre>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val INLINE_CODE_REGEX = Regex(
        "<code\\b[^>]*>(.*?)</code>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val LIST_ITEM_REGEX = Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val BLOCK_BREAK_REGEX = Regex(
        "</?(?:p|div|section|article|main|header|footer|aside|nav|blockquote|ul|ol|table|tr|hr)\\b[^>]*>|<br\\s*/?>",
        RegexOption.IGNORE_CASE,
    )
    private val TAG_REGEX = Regex("<[^>]+>")
    private val NUMERIC_ENTITY_REGEX = Regex("&#(x?[0-9a-fA-F]+);")
    private val MULTI_SPACE_REGEX = Regex("[ \\t\\x0B\\f\\r]+")
    private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")

    fun extractTitle(html: String): String {
        val raw = TITLE_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()
        return decodeEntities(TAG_REGEX.replace(raw, "")).replace(MULTI_SPACE_REGEX, " ").trim()
    }

    fun toMarkdown(html: String): String = extract(html, asMarkdown = true)

    fun toPlainText(html: String): String = extract(html, asMarkdown = false)

    private fun extract(html: String, asMarkdown: Boolean): String {
        var text = COMMENT_REGEX.replace(html, "")
        text = STRIP_BLOCK_REGEX.replace(text, "\n")
        if (asMarkdown) {
            text = CODE_BLOCK_REGEX.replace(text) { m ->
                "\n```\n${cleanInline(m.groupValues[1])}\n```\n"
            }
            text = INLINE_CODE_REGEX.replace(text) { m ->
                "`${cleanInline(m.groupValues[1])}`"
            }
            text = HEADING_REGEX.replace(text) { m ->
                val level = m.groupValues[1].toIntOrNull()?.coerceIn(1, 6) ?: 2
                val title = cleanInline(m.groupValues[2])
                if (title.isBlank()) "\n" else "\n${"#".repeat(level)} $title\n"
            }
            text = LINK_REGEX.replace(text) { m ->
                val href = m.groupValues[1].trim()
                val label = cleanInline(m.groupValues[2])
                when {
                    label.isBlank() -> ""
                    href.startsWith("javascript:", ignoreCase = true) -> label
                    else -> "[$label]($href)"
                }
            }
        }
        text = LIST_ITEM_REGEX.replace(text, if (asMarkdown) "\n- " else "\n• ")
        text = BLOCK_BREAK_REGEX.replace(text, "\n")
        text = TAG_REGEX.replace(text, " ")
        text = decodeEntities(text)
        return text.lineSequence()
            .map { line -> MULTI_SPACE_REGEX.replace(line, " ").trim() }
            .joinToString("\n")
            .let { MULTI_NEWLINE_REGEX.replace(it, "\n\n") }
            .trim()
    }

    private fun cleanInline(raw: String): String =
        decodeEntities(TAG_REGEX.replace(raw, "")).replace(MULTI_SPACE_REGEX, " ").trim()

    internal fun decodeEntities(input: String): String {
        if ('&' !in input) return input
        var out = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        out = NUMERIC_ENTITY_REGEX.replace(out) { m ->
            val token = m.groupValues[1]
            val code = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (code != null && code in 1..0x10FFFF && !Character.isISOControl(code)) {
                String(Character.toChars(code))
            } else {
                m.value
            }
        }
        return out
    }
}
