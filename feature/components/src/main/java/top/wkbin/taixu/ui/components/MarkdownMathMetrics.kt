package top.wkbin.taixu.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ratex.DisplayList
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

@Immutable
internal data class InlineMathSpec(
    val id: String,
    val displayList: DisplayList,
    val rangeStart: Int,
    val rangeEnd: Int,
    val leadingSpaceEm: Float,
    val trailingSpaceEm: Float,
)

@Immutable
internal data class InlineMathBoxMetrics(
    val boxWidthPx: Int,
    val boxHeightPx: Int,
    val contentWidthPx: Int,
    val mathFontSizePx: Float,
    val drawLeftPx: Float,
    val drawTopPx: Float,
    val scrollable: Boolean,
)

internal fun computeInlineMathBoxMetrics(
    displayListWidthEm: Double,
    displayListHeightEm: Double,
    displayListDepthEm: Double,
    hasItems: Boolean,
    textFontSizePx: Float,
    fontAscentPx: Int,
    fontDescentPx: Int,
    leadingSpaceEm: Float,
    trailingSpaceEm: Float,
    maxAvailableWidthPx: Int,
): InlineMathBoxMetrics {
    val safeTextFontPx = textFontSizePx.coerceAtLeast(1f)
    val baseMathFontSizePx = safeTextFontPx * INLINE_MATH_FONT_SCALE
    val leadingPadPx = (INLINE_OVERHANG_SAFETY_EM + leadingSpaceEm) * safeTextFontPx
    val trailingPadPx = (INLINE_OVERHANG_SAFETY_EM + trailingSpaceEm) * safeTextFontPx
    val horizontalPadPx = leadingPadPx + trailingPadPx
    val naturalFormulaWidthPx = (displayListWidthEm * baseMathFontSizePx).toFloat().coerceAtLeast(0f)
    val safeMaxWidthPx = maxAvailableWidthPx.coerceAtLeast(ceil(horizontalPadPx + 8f).toInt())

    val mathFontSizePx: Float
    val scrollable: Boolean
    val contentWidthPx: Int
    val boxWidthPx: Int

    if (naturalFormulaWidthPx + horizontalPadPx <= safeMaxWidthPx) {
        mathFontSizePx = baseMathFontSizePx
        scrollable = false
        contentWidthPx = ceil(naturalFormulaWidthPx + horizontalPadPx).toInt().coerceAtLeast(1)
        boxWidthPx = contentWidthPx
    } else {
        val fitScale = if (naturalFormulaWidthPx > 0f) {
            (safeMaxWidthPx - horizontalPadPx).coerceAtLeast(1f) / naturalFormulaWidthPx
        } else {
            1f
        }
        if (fitScale >= MIN_INLINE_FIT_SCALE) {
            mathFontSizePx = baseMathFontSizePx * fitScale
            scrollable = false
            val scaledTotalPx = (displayListWidthEm * mathFontSizePx).toFloat() + horizontalPadPx
            contentWidthPx = ceil(scaledTotalPx).toInt().coerceIn(1, safeMaxWidthPx)
            boxWidthPx = contentWidthPx
        } else {
            mathFontSizePx = baseMathFontSizePx * OVERFLOW_INLINE_FONT_SCALE
            scrollable = true
            val fullTotalPx = (displayListWidthEm * mathFontSizePx).toFloat() + horizontalPadPx
            contentWidthPx = ceil(fullTotalPx).toInt().coerceAtLeast(safeMaxWidthPx)
            boxWidthPx = safeMaxWidthPx
        }
    }

    val bleedPx = if (hasItems) 1f else 0f
    val heightAboveBaselinePx = (displayListHeightEm * mathFontSizePx).toFloat() + bleedPx
    val depthBelowBaselinePx = (displayListDepthEm * mathFontSizePx).toFloat() + bleedPx
    val textCenterPx = (fontAscentPx + fontDescentPx) / 2f
    val halfSpanPx = max(
        heightAboveBaselinePx + textCenterPx,
        depthBelowBaselinePx - textCenterPx,
    ).coerceAtLeast(1f)
    val boxHeightPx = ceil(2f * halfSpanPx).toInt() + 2
    val topFromBaselinePx = (fontAscentPx + fontDescentPx - boxHeightPx) / 2
    val drawTopPx = -topFromBaselinePx.toFloat() - heightAboveBaselinePx

    return InlineMathBoxMetrics(
        boxWidthPx = boxWidthPx,
        boxHeightPx = boxHeightPx,
        contentWidthPx = contentWidthPx,
        mathFontSizePx = mathFontSizePx,
        drawLeftPx = leadingPadPx,
        drawTopPx = drawTopPx,
        scrollable = scrollable,
    )
}

internal fun Modifier.mathHorizontalOverflowFade(scrollState: ScrollState): Modifier = this
    .graphicsLayer {
        compositingStrategy = if (scrollState.maxValue > 0) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
    }
    .drawWithContent {
        drawContent()
        val maxScroll = scrollState.maxValue
        if (maxScroll <= 0 || size.width <= 0f) return@drawWithContent
        val maxFadePx = min(16.dp.toPx(), size.width * 0.12f)
        val leftFadePx = min(scrollState.value.toFloat(), maxFadePx)
        if (leftFadePx > 0.5f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startX = 0f,
                    endX = leftFadePx,
                ),
                size = Size(leftFadePx, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        val rightFadePx = min((maxScroll - scrollState.value).toFloat(), maxFadePx)
        if (rightFadePx > 0.5f) {
            val startX = size.width - rightFadePx
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startX = startX,
                    endX = size.width,
                ),
                topLeft = Offset(startX, 0f),
                size = Size(rightFadePx, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

internal fun AnnotatedString.resolveSpanColor(start: Int, end: Int): Color? =
    spanStyles.lastOrNull { range ->
        range.start <= start && range.end >= end && range.item.color != Color.Unspecified
    }?.item?.color

internal fun Density.exactPlaceholderSp(targetPx: Int): TextUnit =
    (targetPx - 0.02f).coerceAtLeast(0.5f).toSp()

private const val INLINE_MATH_FONT_SCALE = 1.06f
private const val INLINE_OVERHANG_SAFETY_EM = 0.05f
private const val MIN_INLINE_FIT_SCALE = 0.78f
private const val OVERFLOW_INLINE_FONT_SCALE = 0.92f
