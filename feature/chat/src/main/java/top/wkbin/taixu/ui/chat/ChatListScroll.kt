package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import top.wkbin.taixu.ui.components.runProgrammaticScroll

/** Last item index for [LazyListState.scrollToItem], or null when the list has not laid out yet. */
internal fun lastLazyItemIndex(totalItemsCount: Int): Int? =
    (totalItemsCount - 1).takeIf { it >= 0 }

/**
 * Scroll helpers that never pass a negative index into LazyListState.
 *
 * `layoutInfo.totalItemsCount` is 0 before the first measure and during IME relayout;
 * `count - 1` would then crash with `Index should be non-negative (-1)`.
 */
internal suspend fun LazyListState.safeScrollToLastItem(animated: Boolean = false) {
    val index = lastLazyItemIndex(layoutInfo.totalItemsCount) ?: return
    safeScrollToItem(index, animated)
}

internal suspend fun LazyListState.safeScrollToItem(index: Int, animated: Boolean = false) {
    val lastIndex = lastLazyItemIndex(layoutInfo.totalItemsCount) ?: return
    val safeIndex = index.coerceIn(0, lastIndex)
    runCatching {
        // 动画滚动经串行器启动：与用户拖拽或其他程序化滚动重叠时，
        // 框架会在拖拽分派进入时抛出 "entered drag with non-zero pending scroll" 闪退。
        if (animated) runProgrammaticScroll { animateScrollToItem(safeIndex) } else scrollToItem(safeIndex)
    }
}

/**
 * 跳到列表绝对底部：先定位末项，再越过其剩余高度。末项高于视口时 scrollToItem 只会停在
 * 该项顶部，流式增长的正文尾部仍在视口之外；scrollBy 越过剩余距离才能停在真实底部。
 */
internal suspend fun LazyListState.safeScrollToAbsoluteBottom() {
    safeScrollToLastItem()
    try {
        scrollBy(1_000_000f)
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (_: Exception) {
        // 补跳失败可容忍（布局已变化），但不能吞掉协程取消
    }
}

/**
 * 合并首屏切换/新发送回底与流式输出防抖跟随：
 * 流式输出时经 [conflate] 合并高频 token 并限制最低 90ms 节拍，降低帧抖动与发热；
 * 用户上滑后立刻终止流式追底协程，绝不与阅读抢焦点。
 */
@Composable
internal fun ChatAutoFollowEffect(
    listState: LazyListState,
    currentSessionKey: String,
    messageCount: Int,
    lastMessageIsUser: Boolean,
    lastMessageSignature: String,
    running: Boolean,
    followLatest: Boolean,
    positionedSessionKey: MutableState<String?>,
) {
    var lastSeenMessageCount by remember(currentSessionKey) { mutableStateOf(messageCount) }
    LaunchedEffect(currentSessionKey, messageCount, lastMessageIsUser) {
        val userSent = messageCount > lastSeenMessageCount && lastMessageIsUser
        lastSeenMessageCount = messageCount
        if (messageCount > 0) {
            val reposition = positionedSessionKey.value != currentSessionKey
            if (reposition) positionedSessionKey.value = currentSessionKey
            if (reposition || userSent) {
                delay(30)
                listState.safeScrollToAbsoluteBottom()
            }
        }
    }
    val latestSignature by rememberUpdatedState(lastMessageSignature)
    val isRunning by rememberUpdatedState(running)
    val hasMessages by rememberUpdatedState(messageCount > 0)
    LaunchedEffect(followLatest, currentSessionKey) {
        if (!followLatest) return@LaunchedEffect
        snapshotFlow { latestSignature }
            .conflate()
            .collect {
                if (hasMessages) {
                    delay(if (isRunning) 90L else 30L)
                    listState.safeScrollToAbsoluteBottom()
                }
            }
    }
}
