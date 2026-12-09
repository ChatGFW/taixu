package top.wkbin.taixu.harness.validation

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.bot.memory.BotMemoryReviewService

class ToolCallLoopPreviewTest {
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
    fun `previewArguments leaves short strings untouched and truncates cleanly at surrogate boundaries`() {
        val shortJson = """{"path":"a.txt"}"""
        assertEquals(shortJson, ToolCallLoopDetector.previewArguments(shortJson, cap = 240))

        // Place rocket straddling cap=10 (indices 9 and 10)
        val raw = "123456789${rocket}tail"
        val preview = ToolCallLoopDetector.previewArguments(raw, cap = 10)
        assertTrue("Expected 9-char prefix before rocket, got: $preview", preview.startsWith("123456789… (+"))
        assertFalse(hasLoneSurrogate(preview))
    }

    @Test
    fun `loop detector bounds huge repeated failed arguments without splitting surrogates`() {
        val detector = ToolCallLoopDetector(maxSameCallFailures = 2)
        val args = buildJsonObject {
            put("content", "x".repeat(225) + rocket + "y".repeat(200))
            put("path", "big.txt")
        }
        repeat(2) {
            detector.recordIntent("write", args)
            detector.recordSettled("write", args, success = false, output = "failed")
        }

        val verdict = detector.evaluate("write", args)
        assertTrue(verdict is ToolCallLoopDetector.LoopVerdict.Block)
        val guidance = (verdict as ToolCallLoopDetector.LoopVerdict.Block).guidance
        assertTrue(guidance.contains("… (+"))
        assertFalse(hasLoneSurrogate(guidance))
    }

    @Test
    fun `bot memory review parser never splits surrogate pair on 200-char entry cap`() {
        val entry = "记住：" + "k".repeat(196) + rocket + "tail"
        val parsed = BotMemoryReviewService.parseEntries("""{"entries":["$entry"]}""")
        assertEquals(1, parsed.size)
        assertFalse("Lone surrogate in memory entry: ${parsed.single()}", hasLoneSurrogate(parsed.single()))
        assertEquals(199, parsed.single().length)
    }
}
