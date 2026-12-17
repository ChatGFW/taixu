package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp

internal const val THINKING_TAIL_WINDOW_LINES = 4

internal fun isAssistantMessageStreaming(
    running: Boolean,
    thinkingLive: Boolean,
    messageId: String,
    hasTotalMs: Boolean,
    liveThinkingMessageId: String?,
    lastAssistantMessageId: String?,
    rawIndex: Int,
    lastInputIndex: Int,
): Boolean = (thinkingLive && messageId == liveThinkingMessageId) ||
    (running && messageId == lastAssistantMessageId && !hasTotalMs && rawIndex > lastInputIndex)

internal fun resolveThinkingExpanded(
    manualExpanded: Boolean?,
    live: Boolean,
    defaultExpanded: Boolean,
): Boolean = manualExpanded ?: (live || defaultExpanded)

internal fun resolveThinkingTailWindow(
    manualExpanded: Boolean?,
    defaultExpanded: Boolean,
): Boolean = manualExpanded == null && !defaultExpanded

/**
 * 思考进行中以 4 行有界尾部窗口展开并在顶部渐隐；思考结束或正文开始后同帧收起，
 * 收起动画期间保持高度上限，避免瞬间闪现全文。
 */
@Composable
internal fun ThinkingTailWindow(
    enabled: Boolean,
    lineHeightSp: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    val safeLineHeight = if (lineHeightSp > 0f && !lineHeightSp.isNaN()) lineHeightSp else 20f
    val maxHeight = with(LocalDensity.current) {
        (THINKING_TAIL_WINDOW_LINES * safeLineHeight).sp.toDp()
    }
    Box(
        modifier = modifier
            .heightIn(max = maxHeight)
            .clipToBounds()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (size.height >= maxHeight.toPx() - 1f) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.35f to Color.Black,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(align = Alignment.Bottom, unbounded = true),
        ) {
            content()
        }
    }
}
