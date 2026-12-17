package top.wkbin.taixu.ui.components

import android.util.LruCache
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.core.markdown.MARKDOWN_CACHE_MAX_CHARS
import top.wkbin.taixu.core.markdown.TexMathDelimiters
import top.wkbin.taixu.core.markdown.inlineMarkdownLinkRegex
import top.wkbin.taixu.core.markdown.inlineWebUrlRegex
import top.wkbin.taixu.core.markdown.trimUrlPunctuation
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

@Immutable
private data class BuiltInlineText(
    val annotated: AnnotatedString,
    val mathSpecs: List<InlineMathSpec>,
    val atomicSpans: List<RevealAtomicSpan>,
)

private val inlineSpanCache = object : LruCache<String, BuiltInlineText>(512_000) {
    override fun sizeOf(key: String, value: BuiltInlineText): Int =
        key.length + value.annotated.length + value.mathSpecs.size * 64
}
internal val LocalMarkdownCacheEnabled = staticCompositionLocalOf { true }

@Composable
internal fun InlineText(
    text: String,
    style: TextStyle,
    bold: Boolean = false,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
    subIndex: Int = 0,
) {
    val linkColor = RuntimeTheme.colorScheme.primary
    val isDark = RuntimeTheme.colorScheme.surface.luminance() < 0.5f
    val cacheEnabled = LocalMarkdownCacheEnabled.current
    val inlineCodeBg = if (isDark) Color(0xFF21262D) else Color(0xFFEFF1F4)
    val inlineCodeColor = if (isDark) Color(0xFF79C0FF) else Color(0xFF0969DA)
    val built = remember(text, bold, linkColor, isDark, cacheEnabled) {
        buildInline(text, bold, linkColor, inlineCodeBg, inlineCodeColor, cacheEnabled)
    }
    val fallbackColor = when {
        color != Color.Unspecified -> color
        style.color != Color.Unspecified -> style.color
        else -> RuntimeTheme.colorScheme.onSurface
    }
    val inlineContent = rememberInlineMathContentMap(
        text = built.annotated,
        specs = built.mathSpecs,
        textStyle = style,
        fallbackColor = fallbackColor,
    )
    val reveal = LocalSmoothTextReveal.current
    if (reveal == null) {
        Text(
            text = built.annotated,
            style = style,
            color = color,
            inlineContent = inlineContent,
            modifier = modifier,
        )
    } else {
        val blockIndex = LocalRevealBlockIndex.current
        val revealKey = remember(blockIndex, subIndex) { RevealBlockKey(blockIndex, subIndex) }
        val revealState = rememberSmoothTextRevealState(revealKey, reveal)
        val animatedStyle = remember(style) { style.copy(textMotion = TextMotion.Animated) }
        Text(
            text = built.annotated,
            style = animatedStyle,
            color = color,
            inlineContent = inlineContent,
            modifier = modifier.smoothTextReveal(revealState),
            onTextLayout = { layout ->
                revealState.onTextLayout(built.annotated.text, layout, built.atomicSpans)
            },
        )
    }
}

private fun buildInline(
    text: String,
    forceBold: Boolean,
    linkColor: Color,
    inlineCodeBg: Color,
    inlineCodeColor: Color,
    cacheEnabled: Boolean,
): BuiltInlineText {
    val cacheKey = if (cacheEnabled && text.length <= MARKDOWN_CACHE_MAX_CHARS) {
        "$forceBold|${linkColor.value}|${inlineCodeBg.value}|${inlineCodeColor.value}|$text"
    } else {
        null
    }
    if (cacheKey != null) inlineSpanCache.get(cacheKey)?.let { return it }

    val mathTokens = TexMathDelimiters.findInlineMath(text)
    val specs = mutableListOf<InlineMathSpec>()
    val atomicSpans = mutableListOf<RevealAtomicSpan>()
    var mathCursor = 0

    val built = buildAnnotatedString {
        if (forceBold) pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
        val linkStyles = TextLinkStyles(
            style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
            hoveredStyle = SpanStyle(color = linkColor.copy(alpha = 0.8f)),
            pressedStyle = SpanStyle(color = linkColor.copy(alpha = 0.65f)),
        )
        var i = 0
        while (i < text.length) {
            while (mathCursor < mathTokens.size && mathTokens[mathCursor].start < i) {
                mathCursor++
            }
            val mathToken = mathTokens.getOrNull(mathCursor)
            if (mathToken != null && mathToken.start == i) {
                val displayList = markdownMathLayoutCache.layout(mathToken.latex, mathToken.displayStyle)
                if (displayList != null) {
                    val id = "math_${specs.size}"
                    val startOffset = length
                    appendInlineContent(id, mathToken.rawSource)
                    val endOffset = length
                    specs += InlineMathSpec(
                        id = id,
                        displayList = displayList,
                        rangeStart = startOffset,
                        rangeEnd = endOffset,
                        leadingSpaceEm = if (isCjkAdjacent(text.getOrNull(i - 1))) INLINE_CJK_GAP_EM else 0f,
                        trailingSpaceEm = if (isCjkAdjacent(text.getOrNull(mathToken.end))) INLINE_CJK_GAP_EM else 0f,
                    )
                    atomicSpans += RevealAtomicSpan(startOffset, endOffset)
                } else {
                    append(mathToken.rawSource)
                }
                mathCursor++
                i = mathToken.end
                continue
            }
            when {
                text.startsWith("~~", i) -> {
                    val end = text.indexOf("~~", i + 2)
                    if (end != -1) {
                        pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                        append(text, i + 2, end)
                        pop()
                        i = end + 2
                    } else { append(text[i]); i++ }
                }
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end != -1) {
                        // SemiBold：强调仍可读，避免中文正文里 Bold 显得过重。
                        pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                        append(text, i + 2, end)
                        pop()
                        i = end + 2
                    } else { append(text[i]); i++ }
                }
                text[i] == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end != -1) {
                        pushStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                                fontSize = 12.5.sp,
                                background = inlineCodeBg,
                                color = inlineCodeColor,
                            ),
                        )
                        append(text, i + 1, end)
                        pop()
                        i = end + 1
                    } else { append(text[i]); i++ }
                }
                text.startsWith("[", i) -> {
                    val link = inlineMarkdownLinkRegex.find(text, i)
                    if (link != null && link.range.first == i) {
                        withLink(LinkAnnotation.Url(link.groupValues[2], linkStyles)) {
                            append(link.groupValues[1])
                        }
                        i = link.range.last + 1
                    } else { append(text[i]); i++ }
                }
                text.regionMatches(i, "https://", 0, 8, ignoreCase = true) ||
                    text.regionMatches(i, "http://", 0, 7, ignoreCase = true) -> {
                    val match = inlineWebUrlRegex.find(text, i)
                    if (match != null && match.range.first == i) {
                        val url = trimUrlPunctuation(match.value)
                        withLink(LinkAnnotation.Url(url, linkStyles)) { append(url) }
                        i += url.length
                    } else { append(text[i]); i++ }
                }
                text[i] == '*' -> {
                    val end = text.indexOf('*', i + 1)
                    if (end != -1 && text.getOrNull(end + 1) != '*') {
                        pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                        append(text, i + 1, end)
                        pop()
                        i = end + 1
                    } else { append(text[i]); i++ }
                }
                else -> { append(text[i]); i++ }
            }
        }
        if (forceBold) pop()
    }
    val result = BuiltInlineText(built, specs, atomicSpans)
    if (cacheKey != null) inlineSpanCache.put(cacheKey, result)
    return result
}

private fun isCjkAdjacent(ch: Char?): Boolean {
    if (ch == null) return false
    val code = ch.code
    return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
}

private const val INLINE_CJK_GAP_EM = 0.14f

internal fun clearInlineMarkdownCache() {
    inlineSpanCache.evictAll()
    markdownMathLayoutCache.clear()
}
