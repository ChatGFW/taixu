package top.wkbin.taixu.harness.compaction

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.AgentSkill
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.skill.SkillEvolutionAdvisor

class CompactionAndSkillUnicodeTest {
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
    fun `compaction steward and conversation text never split UTF-16 surrogate pairs`() {
        val outputBoundary = "a".repeat(194) + rocket + "tail" // "工具结果: " (6 chars) + 194 = 200 -> boundary inside rocket
        val longThinking = "t".repeat(1199) + rocket + "end"
        val longArg = "p".repeat(239) + rocket + "end"
        val longResult = "r".repeat(1999) + rocket + "end"
        val messages = listOf(
            UserMessage("u1", 1L, "b".repeat(15) + rocket + "more"),
            AssistantText("a1", 2L, "hello " + rocket + " world", reasoning = longThinking),
            ToolCall("tc1", 3L, HarnessTool.READ, buildJsonObject { put("path", longArg) }),
            ToolResult("tr1", 4L, "tc1", success = true, output = outputBoundary),
            ToolResult("tr2", 5L, "tc1", success = true, output = longResult),
        )

        val transcript = CompactionSteward.recentTranscript(messages, maxChars = 19)
        assertFalse("Lone surrogate in recentTranscript: $transcript", hasLoneSurrogate(transcript))

        val serialized = ConversationText.serialize(messages, maxChars = 60)
        assertFalse("Lone surrogate in serialized head/tail clip: $serialized", hasLoneSurrogate(serialized))

        val fullSerialized = ConversationText.serialize(messages)
        assertFalse("Lone surrogate in thinking/arg/toolResult truncation", hasLoneSurrogate(fullSerialized))
    }

    @Test
    fun `skill evolution advisor never splits surrogate pairs in catalog, digest, or proposals`() {
        val digestMsg = listOf(
            UserMessage("u1", 1L, "u".repeat(1999) + rocket + "end"),
            ToolCall("tc1", 2L, HarnessTool.READ, buildJsonObject { put("k", "x".repeat(220) + rocket) }),
            ToolResult("tr1", 3L, "tc1", success = true, output = "o".repeat(299) + rocket + "tail"),
            AssistantText("a1", 4L, "r".repeat(1499) + rocket + "done"),
        )
        val digest = SkillEvolutionAdvisor.buildConversationDigest(digestMsg)
        assertNotNull(digest)
        assertFalse("Lone surrogate in digest", hasLoneSurrogate(digest!!))

        val skills = listOf(
            AgentSkill(
                id = "s1",
                name = "Test",
                description = "d".repeat(79) + rocket + "tail",
                systemPrompt = "prompt",
            ),
        )
        val prompt = SkillEvolutionAdvisor.buildAdvisorUserPrompt(digest, skills)
        assertFalse("Lone surrogate in advisor prompt", hasLoneSurrogate(prompt))

        val jsonPayload = """
            {
              "action": "create",
              "name": "${"n".repeat(19)}${rocket}extra",
              "description": "${"d".repeat(79)}${rocket}extra",
              "trigger": "${"t".repeat(19)}${rocket}x",
              "system_prompt": "${"s".repeat(20)}",
              "reason": "${"r".repeat(199)}${rocket}why"
            }
        """.trimIndent()
        val parsed = SkillEvolutionAdvisor.parseAdvisorResponse(jsonPayload)
        assertNotNull(parsed)
        assertFalse(hasLoneSurrogate(parsed!!.name))
        assertFalse(hasLoneSurrogate(parsed.description))
        assertFalse(hasLoneSurrogate(parsed.trigger!!))
        assertFalse(hasLoneSurrogate(parsed.reason))
        assertTrue(parsed.name.length == 19)
    }
}
