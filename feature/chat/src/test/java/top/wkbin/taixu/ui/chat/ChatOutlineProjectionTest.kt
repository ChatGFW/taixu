package top.wkbin.taixu.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.UserMessage

class ChatOutlineProjectionTest {

    @Test
    fun `projects turns counts tool calls per turn and filters by user or query`() {
        val messages = listOf(
            UserMessage(id = "u1", createdAt = 100L, text = "帮我查一下目录\n补充说明"),
            ToolCall(id = "t1", createdAt = 110L, tool = HarnessTool.BASE),
            ToolCall(id = "t2", createdAt = 120L, tool = HarnessTool.READ),
            AssistantText(id = "a1", createdAt = 130L, text = "已完成目录检查"),
            UserMessage(id = "u2", createdAt = 200L, text = "运行单测"),
            AssistantText(id = "a2", createdAt = 210L, text = "全部通过"),
        )

        val entries = projectChatOutline(messages)
        assertEquals(4, entries.size)
        assertEquals(1, entries[0].turnIndex)
        assertTrue(entries[0].fromUser)
        assertEquals(1, entries[1].turnIndex)
        assertFalse(entries[1].fromUser)
        assertEquals(2, entries[1].toolCallCount)
        assertEquals(2, entries[2].turnIndex)
        assertEquals(0, entries[3].toolCallCount)

        val questionsOnly = filterChatOutline(entries, query = "", onlyUserQuestions = true)
        assertEquals(listOf("u1", "u2"), questionsOnly.map { it.id })

        val byTurn = filterChatOutline(entries, query = "#2", onlyUserQuestions = false)
        assertEquals(listOf("u2", "a2"), byTurn.map { it.id })
    }
}
