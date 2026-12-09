package top.wkbin.taixu.harness

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import top.wkbin.taixu.runtime.shell.CommandResult

class ContextWindowUnicodeTest {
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
    fun `compactToolOutput preserves UTF-16 surrogate pairs across every tool category`() {
        val cases = listOf(
            "write" to ("w".repeat(159) + rocket + "tail"),
            "edit" to ("e".repeat(159) + rocket + "tail"),
            "read" to ("r".repeat(599) + rocket + "tail"),
            "base" to ("b".repeat(499) + rocket + "tail"),
            "process" to ("p".repeat(299) + rocket + "tail"),
            "search_web" to ("g".repeat(179) + rocket + "tail"),
        )
        for ((tool, output) in cases) {
            val compacted = ContextWindowPolicy.compactToolOutput(tool, null, output, success = true)
            assertFalse("Lone surrogate in compactToolOutput($tool): $compacted", hasLoneSurrogate(compacted))
        }
    }

    @Test
    fun `buildHistorySummary avoids lone surrogates on field and overall boundaries`() {
        val longPath = "/work/" + "d".repeat(173) + rocket + "/file.txt"
        val messages = listOf(
            UserMessage("u1", 1L, "u".repeat(239) + rocket + " 必须 " + "c".repeat(219) + rocket + " end"),
            ToolCall(
                id = "tc1",
                createdAt = 2L,
                tool = HarnessTool.BASE,
                args = buildJsonObject { put("command", "cmd " + "x".repeat(475) + rocket + "z") },
            ),
            ToolResult("tr1", 3L, "tc1", success = false, output = "err " + "y".repeat(475) + rocket + "z $longPath"),
            AssistantText(
                id = "a1",
                createdAt = 4L,
                text = "决定：" + "d".repeat(216) + rocket + " tail " + "a".repeat(599) + rocket + " end",
            ),
            UserMessage("u2", 5L, "q".repeat(319) + rocket + " more"),
        )

        val summary = ContextWindowPolicy.buildHistorySummary(messages)
        assertFalse("Lone surrogate in buildHistorySummary: $summary", hasLoneSurrogate(summary))
    }

    @Test
    fun `classifyDenial never splits surrogate pair on 120-char stderr cap`() {
        val stderrLine = "proot error: " + "k".repeat(106) + rocket + " trailing details"
        val denial = ExecutionEnvironmentClassifier.classifyDenial(
            CommandResult(exitCode = 1, stdout = "", stderr = stderrLine, durationMs = 10L),
        )
        assertNotNull(denial)
        assertFalse("Lone surrogate in denial summary", hasLoneSurrogate(denial!!.summary))
    }
}
