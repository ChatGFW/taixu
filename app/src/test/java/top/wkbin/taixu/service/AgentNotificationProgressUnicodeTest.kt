package top.wkbin.taixu.service

import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.UserMessage

class AgentNotificationProgressUnicodeTest {
    private val rocket = "\uD83D\uDE80"

    private fun hasLoneSurrogate(text: String): Boolean {
        for (i in text.indices) {
            val c = text[i]
            if (c.isHighSurrogate() && (i + 1 >= text.length || !text[i + 1].isLowSurrogate())) return true
            if (c.isLowSurrogate() && (i - 1 < 0 || !text[i - 1].isHighSurrogate())) return true
        }
        return false
    }

    @Test
    fun `agentNotificationProgress avoids lone surrogates on status and tool name caps`() {
        val status = "s".repeat(239) + rocket + "tail"
        val rawTool = "m".repeat(79) + rocket + "name"
        val progress = agentNotificationProgress(
            state = SessionRunState.RUNNING,
            status = status,
            messages = listOf(
                UserMessage("u1", 1L, "hi"),
                ToolCall("tc1", 2L, HarnessTool.MCP, buildJsonObject {}, rawToolName = rawTool),
            ),
        )

        assertTrue(progress.contains("当前工具"))
        assertFalse("Lone surrogate in notification progress: $progress", hasLoneSurrogate(progress))
    }
}
