package top.wkbin.taixu.harness.mcp

import java.io.ByteArrayInputStream
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSpillAndClockHardeningTest {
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
    fun `redactPreview avoids splitting UTF-16 surrogate pairs at maxChars`() {
        val raw = "token=secret_123 " + "x".repeat(25) + rocket + "tail"
        // "token=[REDACTED] " is bounded; test boundary directly across the rocket
        val redacted = RedactingSpillWriter.redactPreview(
            raw = "a".repeat(19) + rocket + "secret_123",
            maxChars = 20,
            secretValues = listOf("secret_123"),
        )
        assertFalse("Lone surrogate in preview: $redacted", hasLoneSurrogate(redacted))
        assertTrue(redacted.length == 19)
    }

    @Test
    fun `readBounded spill preview preserves valid UTF-16 pairs`() {
        val dir = Files.createTempDirectory("mcp-spill-unicode").toFile()
        try {
            val payloadText = "a".repeat(McpResponseSizeLimiter.PREVIEW_MAX_CHARS - 1) + rocket + "z".repeat(4096)
            val payload = McpResponseSizeLimiter.readBounded(
                input = ByteArrayInputStream(payloadText.toByteArray(Charsets.UTF_8)),
                maxInlineBytes = 2500L,
                maxSpillBytes = 65_536L,
                spillDirectory = dir,
            )
            assertTrue(payload is McpResponseSizeLimiter.Payload.Spilled)
            val preview = (payload as McpResponseSizeLimiter.Payload.Spilled).previewText
            assertFalse("Lone surrogate in spilled previewText", hasLoneSurrogate(preview))
        } finally {
            dir.deleteRecursively()
        }
    }
}
