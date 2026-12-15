package top.wkbin.taixu.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageMetaRevealTest {

    @Test
    fun `simplifies repeated vendor prefixes and formats timestamp model and duration`() {
        assertNull(simplifyModelLabel("  "))
        assertEquals("deepseek-v3", simplifyModelLabel("deepseek/deepseek-v3"))
        assertEquals("openai/gpt-4o", simplifyModelLabel("openai/gpt-4o"))

        val line = formatMessageMetaLine(
            createdAt = 12345L,
            modelId = "anthropic/anthropic-claude-4",
            totalMs = 1580L,
            formatTime = { "12-15 12:00:00" },
        )
        assertEquals("12-15 12:00:00 · anthropic-claude-4 · 1.6s", line)

        val userLine = formatMessageMetaLine(
            createdAt = 12345L,
            modelId = null,
            totalMs = 420L,
            formatTime = { "12-15 12:01:00" },
        )
        assertEquals("12-15 12:01:00 · 420ms", userLine)
    }
}
