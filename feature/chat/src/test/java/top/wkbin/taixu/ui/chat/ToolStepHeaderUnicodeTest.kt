package top.wkbin.taixu.ui.chat

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall

class ToolStepHeaderUnicodeTest {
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
    fun `toolStepTarget and hashlineOpsPreviewLines avoid lone surrogates`() {
        val targetName = "f".repeat(99) + rocket + "file.kt"
        val call = ToolCall(
            id = "tc1",
            createdAt = 1L,
            tool = HarnessTool.READ,
            args = buildJsonObject { put("path", "/workspace/$targetName") },
        )
        val target = toolStepTarget(call)
        assertNotNull(target)
        assertEquals(99, target!!.length)
        assertFalse(hasLoneSurrogate(target))

        val opsArgs = buildJsonObject {
            put(
                "ops",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("op", "replace")
                            put("start", "1:aa")
                            put("content", "c".repeat(79) + rocket + "tail")
                        },
                    )
                },
            )
        }
        val lines = hashlineOpsPreviewLines(opsArgs)
        assertEquals(1, lines.size)
        assertFalse("Lone surrogate in hashline op preview: ${lines.single()}", hasLoneSurrogate(lines.single()))
    }
}
