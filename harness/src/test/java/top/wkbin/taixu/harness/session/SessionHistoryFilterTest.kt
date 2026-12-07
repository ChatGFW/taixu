package top.wkbin.taixu.harness.session

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage

class SessionHistoryFilterTest {
    private val sampleMessages: List<HarnessMessage> = listOf(
        UserMessage(id = "u1", createdAt = 1_000L, text = "检查构建配置"),
        ToolCall(
            id = "c1",
            createdAt = 2_000L,
            tool = HarnessTool.READ,
            args = buildJsonObject { put("path", "build.gradle.kts") },
            rawToolName = "read",
        ),
        ToolResult(
            id = "r1",
            createdAt = 2_500L,
            toolCallId = "c1",
            success = true,
            output = "kotlinVersion = 2.4.0",
        ),
        ToolCall(
            id = "c2",
            createdAt = 3_000L,
            tool = HarnessTool.BASE,
            args = buildJsonObject { put("command", "./gradlew assembleDebug") },
            rawToolName = "base",
        ),
        ToolResult(
            id = "r2",
            createdAt = 3_500L,
            toolCallId = "c2",
            success = false,
            output = "Compilation error: Unresolved reference foo",
        ),
        AssistantText(id = "a1", createdAt = 4_000L, text = "构建失败，存在未解析符号 foo"),
    )

    private fun textOf(message: HarnessMessage): String = when (message) {
        is UserMessage -> message.text
        is AssistantText -> message.text
        is ToolCall -> "${message.rawToolName.orEmpty()} ${message.args}"
        is ToolResult -> message.output
        else -> ""
    }

    @Test
    fun `structured filter finds failed tool calls and results without query`() {
        val hits = SessionHistoryMatcher.filterAndScore(
            messages = sampleMessages,
            filter = HistorySearchFilter(onlyErrors = true),
            limit = 8,
            searchableText = ::textOf,
        )
        assertEquals(listOf("r2", "c2"), hits.map { it.message.id })
        assertEquals(listOf(4, 3), hits.map { it.index })
    }

    @Test
    fun `structured filter combines tool name role and time window`() {
        val readResultHits = SessionHistoryMatcher.filterAndScore(
            messages = sampleMessages,
            filter = HistorySearchFilter(toolName = "read", role = "tool_result"),
            limit = 8,
            searchableText = ::textOf,
        )
        assertEquals(listOf("r1"), readResultHits.map { it.message.id })

        val windowedHits = SessionHistoryMatcher.filterAndScore(
            messages = sampleMessages,
            filter = HistorySearchFilter(sinceMs = 3_000L, untilMs = 4_000L, role = "assistant"),
            limit = 8,
            searchableText = ::textOf,
        )
        assertEquals(listOf("a1"), windowedHits.map { it.message.id })
    }

    @Test
    fun `empty filter returns empty list`() {
        val hits = SessionHistoryMatcher.filterAndScore(
            messages = sampleMessages,
            filter = HistorySearchFilter(),
            limit = 8,
            searchableText = ::textOf,
        )
        assertTrue(hits.isEmpty())
    }
}
