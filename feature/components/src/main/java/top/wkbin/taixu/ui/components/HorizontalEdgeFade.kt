package top.wkbin.taixu.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 横向滚动条自适应边缘渐隐修饰符（净室移植自 dsh-Go `HorizontalEdgeFade`）：
 * 仅当存在被裁切的隐藏内容时（[canScrollBackward] / [canScrollForward]）绘制渐隐遮罩，未溢出时零开销。
 */
fun Modifier.horizontalEdgeFade(
    scrollState: ScrollState,
    edgeWidth: Dp = 20.dp,
): Modifier = applyHorizontalFade(
    fadeStart = scrollState.canScrollBackward,
    fadeEnd = scrollState.canScrollForward,
    edgeWidth = edgeWidth,
)

fun Modifier.horizontalEdgeFade(
    listState: LazyListState,
    edgeWidth: Dp = 20.dp,
): Modifier = applyHorizontalFade(
    fadeStart = listState.canScrollBackward,
    fadeEnd = listState.canScrollForward,
    edgeWidth = edgeWidth,
)

private fun Modifier.applyHorizontalFade(
    fadeStart: Boolean,
    fadeEnd: Boolean,
    edgeWidth: Dp,
): Modifier {
    if (!fadeStart && !fadeEnd) return this
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val w = size.width
            if (w <= 1f) return@drawWithContent
            val edgePx = edgeWidth.toPx().coerceAtMost(w * 0.25f)
            if (edgePx <= 0f) return@drawWithContent
            val edgeFraction = (edgePx / w).coerceIn(0f, 0.45f)
            val stops = arrayOf(
                0f to if (fadeStart) Color.Transparent else Color.Black,
                edgeFraction to Color.Black,
                (1f - edgeFraction) to Color.Black,
                1f to if (fadeEnd) Color.Transparent else Color.Black,
            )
            drawRect(
                brush = Brush.horizontalGradient(colorStops = stops),
                blendMode = BlendMode.DstIn,
            )
        }
}
