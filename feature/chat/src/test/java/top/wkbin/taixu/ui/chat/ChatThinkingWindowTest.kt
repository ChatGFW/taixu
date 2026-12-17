package top.wkbin.taixu.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatThinkingWindowTest {

    @Test
    fun `thinking tail window opens during live thinking and collapses on answer text`() {
        // 思考进行中（默认折叠模式）：自动展开 + 4 行尾部窗口
        assertTrue(resolveThinkingExpanded(manualExpanded = null, live = true, defaultExpanded = false))
        assertTrue(resolveThinkingTailWindow(manualExpanded = null, defaultExpanded = false))

        // 正文开始输出（live 转为 false）：同帧自动收起，同时维持尾部窗口上限以防闪现全文
        assertFalse(resolveThinkingExpanded(manualExpanded = null, live = false, defaultExpanded = false))
        assertTrue(resolveThinkingTailWindow(manualExpanded = null, defaultExpanded = false))

        // 用户点击尾部窗口展开全文：解除尾部窗口并保持手动展开
        assertTrue(resolveThinkingExpanded(manualExpanded = true, live = false, defaultExpanded = false))
        assertFalse(resolveThinkingTailWindow(manualExpanded = true, defaultExpanded = false))

        // 用户手动收起：保持收起
        assertFalse(resolveThinkingExpanded(manualExpanded = false, live = true, defaultExpanded = false))
    }

    @Test
    fun `default expanded thinking respects full view without tail clipping`() {
        assertTrue(resolveThinkingExpanded(manualExpanded = null, live = true, defaultExpanded = true))
        assertTrue(resolveThinkingExpanded(manualExpanded = null, live = false, defaultExpanded = true))
        assertFalse(resolveThinkingTailWindow(manualExpanded = null, defaultExpanded = true))
    }

    @Test
    fun `isAssistantMessageStreaming covers both thinking and plain text streaming`() {
        assertTrue(
            isAssistantMessageStreaming(
                running = true,
                thinkingLive = false,
                messageId = "a1",
                hasTotalMs = false,
                liveThinkingMessageId = "a1",
                lastAssistantMessageId = "a1",
                rawIndex = 3,
                lastInputIndex = 1,
            ),
        )
        assertFalse(
            isAssistantMessageStreaming(
                running = false,
                thinkingLive = false,
                messageId = "a1",
                hasTotalMs = true,
                liveThinkingMessageId = "a1",
                lastAssistantMessageId = "a1",
                rawIndex = 3,
                lastInputIndex = 1,
            ),
        )
    }
}
