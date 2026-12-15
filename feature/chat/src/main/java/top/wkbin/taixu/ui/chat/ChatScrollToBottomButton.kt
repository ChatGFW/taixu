package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeFloatingActionButton

/**
 * 判断列表是否已离开底部：最后一个可见项不是末项，或末项底边超出视口底端超过 [tolerancePx]。
 * 容差吸收流式增长的单帧增量，避免跟随滚动期间回底按钮闪烁。
 */
internal fun isAwayFromChatBottom(
    total: Int,
    lastIndex: Int?,
    lastEnd: Int,
    viewportEnd: Int,
    tolerancePx: Int = 0,
): Boolean = total > 0 && lastIndex != null && (lastIndex < total - 1 || lastEnd > viewportEnd + tolerancePx)

internal fun isAwayFromChatBottom(listState: LazyListState, tolerancePx: Int = 0): Boolean {
    val layout = listState.layoutInfo
    val last = layout.visibleItemsInfo.lastOrNull() ?: return false
    return isAwayFromChatBottom(layout.totalItemsCount, last.index, last.offset + last.size, layout.viewportEndOffset, tolerancePx)
}

/**
 * 纯状态转移：拖拽中强制停止跟随；停止滚动后滑到底端恢复跟随，惯性滑行期间保持原状
 * 以免用户抬指瞬间还在底部附近导致惯性向上滑动时被流式拉回（借鉴 dsh-Go `#3611`）。
 */
internal fun nextChatFollowState(
    currentlyFollowing: Boolean,
    isDragging: Boolean,
    isScrollInProgress: Boolean,
    awayFromBottom: Boolean,
    canScrollForward: Boolean,
): Boolean = when {
    isDragging -> false
    !canScrollForward -> true
    !isScrollInProgress -> !awayFromBottom
    else -> currentlyFollowing
}

/**
 * 跟随最新消息状态：只有用户手势滚动会中断跟随，程序化定位与惯性衰减收敛后再按真实位置决定是否恢复。
 */
@Composable
internal fun rememberChatFollowLatest(listState: LazyListState): Boolean {
    var following by remember(listState) { mutableStateOf(true) }
    var dragging by remember(listState) { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    dragging = true
                    following = false
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    dragging = false
                    following = nextChatFollowState(
                        currentlyFollowing = following,
                        isDragging = false,
                        isScrollInProgress = listState.isScrollInProgress,
                        awayFromBottom = isAwayFromChatBottom(listState),
                        canScrollForward = listState.canScrollForward,
                    )
                }
                else -> Unit
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(listState.isScrollInProgress, listState.canScrollForward, isAwayFromChatBottom(listState))
        }.collect { (scrolling, canForward, away) ->
            following = nextChatFollowState(
                currentlyFollowing = following,
                isDragging = dragging,
                isScrollInProgress = scrolling,
                awayFromBottom = away,
                canScrollForward = canForward,
            )
        }
    }
    return following
}

/** Separate overlay keeps the jump action above list decorations and clipping. */
@Composable
internal fun ChatMessageViewport(
    listState: LazyListState,
    modifier: Modifier,
    bottomInset: Dp = 0.dp,
    streaming: Boolean = false,
    content: @Composable () -> Unit,
) {
    val followLatest = rememberChatFollowLatest(listState)
    Box(modifier) {
        Box(Modifier.fillMaxSize()) { content() }
        ChatScrollToBottomButton(
            listState = listState,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 8.dp + bottomInset).zIndex(1f),
            suppressed = followLatest,
            streaming = streaming,
        )
    }
}

@Composable
internal fun ChatScrollToBottomButton(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    suppressed: Boolean = false,
    streaming: Boolean = false,
) {
    val tolerance = with(LocalDensity.current) { 64.dp.roundToPx() }
    val away by remember(listState) { derivedStateOf { isAwayFromChatBottom(listState, tolerance) } }
    val visible = !suppressed && away
    val scope = rememberCoroutineScope()
    if (visible) {
        val description = stringResource(R.string.chat_scroll_to_bottom)
        val colors = RuntimeTheme.colorScheme
        if (streaming) {
            Surface(
                modifier = modifier
                    .clip(CircleShape)
                    .clickable { scope.launch { listState.safeScrollToAbsoluteBottom() } }
                    .semantics { contentDescription = description },
                shape = CircleShape,
                color = colors.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(colors.primary))
                    Text("生成中", style = RuntimeTheme.typography.labelMedium, color = colors.onSurface)
                    RuntimeIcon(RuntimeIconName.ArrowUp, Modifier.size(16.dp).rotate(180f), colors.onSurface)
                }
            }
        } else {
            RuntimeFloatingActionButton(
                onClick = { scope.launch { listState.safeScrollToAbsoluteBottom() } },
                modifier = modifier.size(40.dp).semantics { contentDescription = description },
                containerColor = colors.surfaceContainerHigh,
                contentColor = colors.onSurface,
            ) {
                RuntimeIcon(RuntimeIconName.ArrowUp, Modifier.size(20.dp).rotate(180f), colors.onSurface)
            }
        }
    }
}
