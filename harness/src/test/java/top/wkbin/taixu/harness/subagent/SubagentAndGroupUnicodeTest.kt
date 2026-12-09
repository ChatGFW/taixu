package top.wkbin.taixu.harness.subagent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult

class SubagentAndGroupUnicodeTest {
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
    fun `renderSubagentProgressDigest never splits UTF-16 surrogate pairs`() {
        val targetPath = "/work/" + "p".repeat(153) + rocket + "/file.kt"
        val failOutput = "err " + "e".repeat(235) + rocket + " tail"
        val progress = "prog " + "m".repeat(594) + rocket + " done"
        val transcript = listOf(
            ToolCall("tc1", 1L, HarnessTool.EDIT, buildJsonObject { put("path", targetPath) }),
            ToolResult("tr1", 2L, "tc1", success = false, output = failOutput),
            AssistantText("a1", 3L, progress),
        )

        val digest = renderSubagentProgressDigest(transcript)
        assertTrue(digest.contains("最近失败"))
        assertTrue(digest.contains("最后进度说明"))
        assertFalse("Lone surrogate in renderSubagentProgressDigest: $digest", hasLoneSurrogate(digest))
    }
}
