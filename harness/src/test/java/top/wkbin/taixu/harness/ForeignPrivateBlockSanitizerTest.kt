package top.wkbin.taixu.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import top.wkbin.taixu.harness.session.ApiMessageProjector

class ForeignPrivateBlockSanitizerTest {

    private val anthropicModel = ModelConfig(
        name = "claude",
        provider = "anthropic",
        model = "claude-sonnet-4",
        baseUrl = "https://api.anthropic.com/v1",
        apiKey = "anth-key",
        protocol = ApiProtocol.ANTHROPIC,
        reasoningMode = ReasoningMode.ENABLED,
    )

    private val deepSeekModel = ModelConfig(
        name = "deepseek",
        provider = "deepseek",
        model = "deepseek-reasoner",
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "ds-key",
        protocol = ApiProtocol.OPENAI,
    )

    private val geminiModel = ModelConfig(
        name = "gemini",
        provider = "google",
        model = "gemini-2.5-pro",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        apiKey = "gem-key",
        protocol = ApiProtocol.GEMINI,
    )

    @Test
    fun `strips foreign thinking, reasoning, and thought signature across providers`() {
        val thinking = AnthropicThinking.capture(
            anthropicModel,
            listOf(buildJsonObject { put("type", "thinking"); put("thinking", "step"); put("signature", "sig") }),
        )
        val history = listOf<HarnessMessage>(
            UserMessage(id = "u1", createdAt = 1L, text = "hi"),
            AssistantText(
                id = "a1",
                createdAt = 2L,
                text = "calling",
                reasoning = "claude thought",
                providerId = "anthropic",
                modelId = "claude-sonnet-4",
                anthropicThinking = thinking,
            ),
            ToolCall(
                id = "tc1",
                createdAt = 3L,
                tool = HarnessTool.READ,
                args = JsonObject(emptyMap()),
                thoughtSignature = "google_sig_123",
            ),
            ToolResult(id = "tr1", createdAt = 4L, toolCallId = "tc1", success = true, output = "ok"),
        )

        val forSameAnthropic = ApiMessageProjector.project(history, ToolCallMode.NATIVE, false, targetModel = anthropicModel)
        val anthAssistant = forSameAnthropic.first { it.role == "assistant" }
        assertNotNull(anthAssistant.anthropicThinking)
        assertEquals("claude thought", anthAssistant.reasoning_content)
        assertNull(anthAssistant.tool_calls?.first()?.extra_content)

        val forDeepSeek = ApiMessageProjector.project(history, ToolCallMode.NATIVE, false, targetModel = deepSeekModel)
        val dsAssistant = forDeepSeek.first { it.role == "assistant" }
        assertNull(dsAssistant.anthropicThinking)
        assertNull(dsAssistant.reasoning_content)
        assertNull(dsAssistant.tool_calls?.first()?.extra_content)

        val forGemini = ApiMessageProjector.project(history, ToolCallMode.NATIVE, false, targetModel = geminiModel)
        val gemAssistant = forGemini.first { it.role == "assistant" }
        assertNull(gemAssistant.anthropicThinking)
        assertNull(gemAssistant.reasoning_content)
        assertNull(gemAssistant.tool_calls?.first()?.extra_content)
    }

    @Test
    fun `preserves thought signature only for same-origin gemini target`() {
        val history = listOf<HarnessMessage>(
            UserMessage(id = "u1", createdAt = 1L, text = "hi"),
            AssistantText(
                id = "a1",
                createdAt = 2L,
                text = "",
                providerId = "google",
                modelId = "gemini-2.5-pro",
            ),
            ToolCall(
                id = "tc1",
                createdAt = 3L,
                tool = HarnessTool.READ,
                args = JsonObject(emptyMap()),
                thoughtSignature = "valid_gem_sig",
            ),
            ToolResult(id = "tr1", createdAt = 4L, toolCallId = "tc1", success = true, output = "ok"),
        )

        val forGemini = ApiMessageProjector.project(history, ToolCallMode.NATIVE, false, targetModel = geminiModel)
        assertEquals("valid_gem_sig", forGemini.first { it.role == "assistant" }.tool_calls?.first()?.extra_content?.google?.thought_signature)

        val forDeepSeek = ApiMessageProjector.project(history, ToolCallMode.NATIVE, false, targetModel = deepSeekModel)
        assertNull(forDeepSeek.first { it.role == "assistant" }.tool_calls?.first()?.extra_content)
    }

    @Test
    fun `preserves thought signature for pure tool-call turn and google openai-compat endpoint`() {
        val pureToolHistory = listOf<HarnessMessage>(
            UserMessage(id = "u1", createdAt = 1L, text = "hi"),
            ToolCall(
                id = "tc1",
                createdAt = 2L,
                tool = HarnessTool.READ,
                args = JsonObject(emptyMap()),
                thoughtSignature = "pure_tool_sig",
            ),
            ToolResult(id = "tr1", createdAt = 3L, toolCallId = "tc1", success = true, output = "ok"),
        )
        val googleOpenAi = ModelConfig(
            name = "gemini-oa",
            provider = "google",
            model = "gemini-2.5-pro",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            apiKey = "gem-key",
            protocol = ApiProtocol.OPENAI,
        )

        val forGemini = ApiMessageProjector.project(pureToolHistory, ToolCallMode.NATIVE, false, targetModel = geminiModel)
        assertEquals("pure_tool_sig", forGemini.first { it.role == "assistant" }.tool_calls?.first()?.extra_content?.google?.thought_signature)

        val forGoogleOpenAi = ApiMessageProjector.project(pureToolHistory, ToolCallMode.NATIVE, false, targetModel = googleOpenAi)
        assertEquals("pure_tool_sig", forGoogleOpenAi.first { it.role == "assistant" }.tool_calls?.first()?.extra_content?.google?.thought_signature)

        val forDeepSeek = ApiMessageProjector.project(pureToolHistory, ToolCallMode.NATIVE, false, targetModel = deepSeekModel)
        assertNull(forDeepSeek.first { it.role == "assistant" }.tool_calls?.first()?.extra_content)

        // Explicit foreign provider still strips thought_signature even on Google OpenAI-compat.
        val foreignHistory = listOf<HarnessMessage>(
            UserMessage(id = "u1", createdAt = 1L, text = "hi"),
            AssistantText(id = "a1", createdAt = 2L, text = "", providerId = "anthropic", modelId = "claude-sonnet-4"),
            ToolCall(id = "tc1", createdAt = 3L, tool = HarnessTool.READ, args = JsonObject(emptyMap()), thoughtSignature = "stale_sig"),
            ToolResult(id = "tr1", createdAt = 4L, toolCallId = "tc1", success = true, output = "ok"),
        )
        val stripped = ApiMessageProjector.project(foreignHistory, ToolCallMode.NATIVE, false, targetModel = googleOpenAi)
        assertNull(stripped.first { it.role == "assistant" }.tool_calls?.first()?.extra_content)
    }
}
