package top.wkbin.taixu.ui.components

import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ratex.RaTeXRenderer
import kotlin.math.ceil
import top.wkbin.taixu.core.markdown.MdMathBlock
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.chatReadingTypography
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun rememberInlineMathContentMap(
    text: AnnotatedString,
    specs: List<InlineMathSpec>,
    textStyle: TextStyle,
    fallbackColor: Color,
    maxInlineWidthDp: Dp? = null,
): Map<String, InlineTextContent> {
    if (specs.isEmpty()) return emptyMap()
    val fontsReady = RaTeXFontRegistry.rememberFontsReady()
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxWidthPx = with(density) {
        when {
            maxInlineWidthDp != null -> maxInlineWidthDp.roundToPx()
            windowWidthPx > 0 -> (windowWidthPx - 56.dp.roundToPx()).coerceAtLeast(120.dp.roundToPx())
            else -> (screenWidthDp.dp.roundToPx() - 56.dp.roundToPx()).coerceAtLeast(120.dp.roundToPx())
        }
    }
    val baseColor = if (textStyle.color != Color.Unspecified) textStyle.color else fallbackColor
    val typeface = remember(
        fontFamilyResolver,
        textStyle.fontFamily,
        textStyle.fontWeight,
        textStyle.fontStyle,
        textStyle.fontSynthesis,
    ) {
        fontFamilyResolver.resolve(
            fontFamily = textStyle.fontFamily,
            fontWeight = textStyle.fontWeight ?: FontWeight.Normal,
            fontStyle = textStyle.fontStyle ?: FontStyle.Normal,
            fontSynthesis = textStyle.fontSynthesis ?: FontSynthesis.All,
        ).value as? Typeface
    }

    return remember(text, specs, textStyle.fontSize, baseColor, typeface, density, maxWidthPx, fontsReady) {
        val textFontSizePx = with(density) {
            if (textStyle.fontSize != TextUnit.Unspecified) textStyle.fontSize.toPx() else 16.sp.toPx()
        }
        val paint = TextPaint().apply {
            isAntiAlias = true
            this.typeface = typeface
            textSize = textFontSizePx
        }
        val fm = paint.fontMetricsInt

        buildMap(specs.size) {
            for (spec in specs) {
                val spanColor = text.resolveSpanColor(spec.rangeStart, spec.rangeEnd) ?: baseColor
                val metrics = computeInlineMathBoxMetrics(
                    displayListWidthEm = spec.displayList.width,
                    displayListHeightEm = spec.displayList.height,
                    displayListDepthEm = spec.displayList.depth,
                    hasItems = spec.displayList.items.isNotEmpty(),
                    textFontSizePx = textFontSizePx,
                    fontAscentPx = fm.ascent,
                    fontDescentPx = fm.descent,
                    leadingSpaceEm = spec.leadingSpaceEm,
                    trailingSpaceEm = spec.trailingSpaceEm,
                    maxAvailableWidthPx = maxWidthPx,
                )
                val colored = spec.displayList.bindDefaultColor(spanColor)
                val renderer = RaTeXRenderer(
                    colored,
                    metrics.mathFontSizePx,
                    RaTeXFontRegistry::resolveTypeface,
                )
                val placeholder = Placeholder(
                    width = density.exactPlaceholderSp(metrics.boxWidthPx),
                    height = density.exactPlaceholderSp(metrics.boxHeightPx),
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                )
                put(
                    spec.id,
                    InlineTextContent(placeholder) {
                        if (metrics.scrollable) {
                            val contentWidthDp = with(density) { metrics.contentWidthPx.toDp() }
                            val inlineScroll = rememberScrollState()
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .mathHorizontalOverflowFade(inlineScroll)
                                    .horizontalScroll(inlineScroll),
                            ) {
                                Spacer(
                                    modifier = Modifier
                                        .width(contentWidthDp)
                                        .fillMaxHeight()
                                        .drawBehind {
                                            if (!fontsReady) return@drawBehind
                                            drawIntoCanvas { canvas ->
                                                val native = canvas.nativeCanvas
                                                native.save()
                                                native.translate(metrics.drawLeftPx, metrics.drawTopPx)
                                                renderer.draw(native)
                                                native.restore()
                                            }
                                        },
                                )
                            }
                        } else {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .drawBehind {
                                        if (!fontsReady) return@drawBehind
                                        drawIntoCanvas { canvas ->
                                            val native = canvas.nativeCanvas
                                            native.save()
                                            native.translate(metrics.drawLeftPx, metrics.drawTopPx)
                                            renderer.draw(native)
                                            native.restore()
                                        }
                                    },
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun MarkdownDisplayMathBlock(
    block: MdMathBlock,
    modifier: Modifier = Modifier,
) {
    val reading = LocalMarkdownReadingTypography.current ?: chatReadingTypography()
    val reveal = LocalSmoothTextReveal.current
    val blockIndex = LocalRevealBlockIndex.current
    val revealKey = remember(blockIndex) { RevealBlockKey(blockIndex, 0) }
    val displayList = remember(block.latex) {
        markdownMathLayoutCache.layout(block.latex, displayMode = true)
    }

    if (displayList == null) {
        val fallbackStyle = reading.body.copy(
            fontFamily = FontFamily.Monospace,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
        val scrollState = rememberScrollState()
        Box(
            modifier = modifier
                .fillMaxWidth()
                .mathHorizontalOverflowFade(scrollState)
                .horizontalScroll(scrollState)
                .padding(vertical = 2.dp),
        ) {
            if (reveal == null) {
                Text(text = block.rawSource, style = fallbackStyle, softWrap = false)
            } else {
                val revealState = rememberSmoothTextRevealState(revealKey, reveal)
                Text(
                    text = block.rawSource,
                    style = fallbackStyle.copy(textMotion = TextMotion.Animated),
                    softWrap = false,
                    modifier = Modifier.smoothTextReveal(revealState),
                    onTextLayout = { layout -> revealState.onTextLayout(block.rawSource, layout) },
                )
            }
        }
        return
    }

    val fontsReady = RaTeXFontRegistry.rememberFontsReady()
    val density = LocalDensity.current
    val baseSp = if (reading.body.fontSize != TextUnit.Unspecified) reading.body.fontSize else 15.sp
    val fontSizePx = with(density) { (baseSp * 1.13f).toPx() }
    val inkColor = RuntimeTheme.colorScheme.onSurface
    val renderer = remember(displayList, inkColor, fontSizePx) {
        RaTeXRenderer(
            displayList.bindDefaultColor(inkColor),
            fontSizePx,
            RaTeXFontRegistry::resolveTypeface,
        )
    }
    val formulaWidthPx = ceil(renderer.widthPx).toInt().coerceAtLeast(1)
    val formulaHeightPx = ceil(renderer.totalHeightPx).toInt().coerceAtLeast(1)

    val singleLineSource = remember(block.rawSource, block.latex) {
        block.rawSource.replace("\r\n", " ").replace('\n', ' ').ifEmpty { block.latex }
    }
    val annotated = remember(singleLineSource) {
        buildAnnotatedString { appendInlineContent(BLOCK_MATH_INLINE_ID, singleLineSource) }
    }
    val atomicSpans = remember(annotated) { listOf(RevealAtomicSpan(0, annotated.length)) }
    val inlineContent = remember(renderer, formulaWidthPx, formulaHeightPx, density, fontsReady) {
        mapOf(
            BLOCK_MATH_INLINE_ID to InlineTextContent(
                placeholder = Placeholder(
                    width = density.exactPlaceholderSp(formulaWidthPx),
                    height = density.exactPlaceholderSp(formulaHeightPx),
                    placeholderVerticalAlign = PlaceholderVerticalAlign.AboveBaseline,
                ),
            ) {
                Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            if (!fontsReady) return@drawBehind
                            drawIntoCanvas { canvas -> renderer.draw(canvas.nativeCanvas) }
                        },
                )
            },
        )
    }
    val hostTextStyle = remember(reading.body) {
        reading.body.copy(fontSize = 1.sp, lineHeight = 1.sp, textMotion = TextMotion.Animated)
    }

    val scrollState = rememberScrollState()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .mathHorizontalOverflowFade(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (reveal == null) {
            Text(
                text = annotated,
                style = hostTextStyle,
                inlineContent = inlineContent,
                softWrap = false,
            )
        } else {
            val revealState = rememberSmoothTextRevealState(revealKey, reveal)
            Text(
                text = annotated,
                style = hostTextStyle,
                inlineContent = inlineContent,
                softWrap = false,
                modifier = Modifier.smoothTextReveal(revealState),
                onTextLayout = { layout ->
                    revealState.onTextLayout(annotated.text, layout, atomicSpans)
                },
            )
        }
    }
}

private const val BLOCK_MATH_INLINE_ID = "taixu_block_math"
