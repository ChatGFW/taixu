package top.wkbin.taixu.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatListScrollTest {

    @Test
    fun `empty or unmeasured list has no scroll target`() {
        assertNull(lastLazyItemIndex(0))
        assertNull(lastLazyItemIndex(-1))
    }

    @Test
    fun `non-empty list scrolls to the last laid-out item`() {
        assertEquals(0, lastLazyItemIndex(1))
        assertEquals(11, lastLazyItemIndex(12))
    }
    @Test
    fun `jump action detects offscreen messages and clipped final message`() {
        assertEquals(false, isAwayFromChatBottom(0, null, 0, 800))
        assertEquals(false, isAwayFromChatBottom(10, null, 0, 800))
        assertEquals(true, isAwayFromChatBottom(10, 8, 780, 800))
        assertEquals(true, isAwayFromChatBottom(10, 9, 850, 800))
        assertEquals(false, isAwayFromChatBottom(10, 9, 800, 800))
        assertEquals(false, isAwayFromChatBottom(1, 0, 200, 800))
    }

    @Test
    fun `tolerance absorbs streaming growth but not real distance from bottom`() {
        // 流式单帧增量落在容差内：视为仍在底部（回底按钮不闪烁）
        assertEquals(false, isAwayFromChatBottom(10, 9, 850, 800, 64))
        // 超出容差（或末项不是最后一项）：离开底部
        assertEquals(true, isAwayFromChatBottom(10, 9, 900, 800, 64))
        assertEquals(true, isAwayFromChatBottom(10, 8, 850, 800, 64))
    }

    @Test
    fun `follow state stays paused during upward fling and resumes only when settled at bottom`() {
        // 开始拖拽 -> 立即解除跟随
        assertEquals(false, nextChatFollowState(currentlyFollowing = true, isDragging = true, isScrollInProgress = true, awayFromBottom = false, canScrollForward = true))
        // 手指抬起进入惯性甩动阶段：即使仍靠近底部也保持未跟随，避免反向拉回
        assertEquals(false, nextChatFollowState(currentlyFollowing = false, isDragging = false, isScrollInProgress = true, awayFromBottom = false, canScrollForward = true))
        // 滚动停稳且远离底部 -> 保持未跟随
        assertEquals(false, nextChatFollowState(currentlyFollowing = false, isDragging = false, isScrollInProgress = false, awayFromBottom = true, canScrollForward = true))
        // 滚动停稳且到达底部（canScrollForward = false）-> 恢复自动跟随
        assertEquals(true, nextChatFollowState(currentlyFollowing = false, isDragging = false, isScrollInProgress = false, awayFromBottom = false, canScrollForward = false))
    }
}
