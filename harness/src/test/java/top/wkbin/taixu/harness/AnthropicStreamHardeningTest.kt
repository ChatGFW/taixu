package top.wkbin.taixu.harness

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicStreamHardeningTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `decoder throws classified error on unnamed stream error frame`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 0,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )

        val err = runCatching {
            decoder.accept("""{"error":{"type":"rate_limit_error","message":"too many requests 🚀"}}""")
        }.exceptionOrNull()

        assertTrue(err is LlmRateLimitException)
        assertTrue(err!!.message!!.contains("too many requests 🚀"))
    }

    @Test
    fun `decoder rejects refusal stop reason on finish`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 100,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )
        decoder.accept("""{"type":"message_start","message":{"usage":{"input_tokens":100}}}""")
        decoder.accept("""{"type":"message_delta","delta":{"stop_reason":"refusal"},"usage":{"output_tokens":5}}""")
        decoder.accept("""{"type":"message_stop"}""")

        val err = runCatching { decoder.finish() }.exceptionOrNull()
        assertTrue(err is IllegalStateException)
        assertTrue(err!!.message!!.contains("refusal"))
    }

    @Test
    fun `decoder normalizes blank tool use id instead of forwarding empty id`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 0,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )
        decoder.accept("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"","name":"read"}}""")
        decoder.accept("""{"type":"message_stop"}""")

        val result = decoder.finish()
        assertEquals(1, result.toolCalls.size)
        assertEquals("read", result.toolCalls.single().name)
        assertTrue(result.toolCalls.single().id.isNotBlank())
    }

    @Test
    fun `pre-message strict rate_limit_error after ping sets initialRejection and enables key rotation`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 0,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )
        decoder.accept("""{"type":"ping"}""")

        val err = runCatching {
            decoder.accept("""{"type":"error","request_id":"req_1","error":{"type":"rate_limit_error","message":"slow down","details":{"error_code":"429"}}}""")
        }.exceptionOrNull() as LlmRateLimitException

        assertEquals("rate_limit_error", decoder.initialRejection)
        assertTrue(err.allowImmediateKeyRotation)
    }

    @Test
    fun `mid-stream rate_limit_error after message_start keeps key rotation disabled`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 10,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )
        decoder.accept("""{"type":"message_start","message":{"usage":{"input_tokens":10}}}""")

        val err = runCatching {
            decoder.accept("""{"type":"error","error":{"type":"rate_limit_error","message":"late limit"}}""")
        }.exceptionOrNull() as LlmRateLimitException

        assertEquals(null, decoder.initialRejection)
        assertTrue(!err.allowImmediateKeyRotation)
    }

    @Test
    fun `reasoning cap never splits a UTF-16 surrogate pair`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 10,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )
        decoder.accept("""{"type":"message_start","message":{"usage":{"input_tokens":10}}}""")
        val prefix = "a".repeat(ProviderClient.MAX_STREAM_REASONING_CHARS - 1)
        val rocket = "\uD83D\uDE80"
        decoder.accept("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"$prefix$rocket"}}""")
        decoder.accept("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}""")
        decoder.accept("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":1}}""")
        decoder.accept("""{"type":"message_stop"}""")

        val reasoning = decoder.finish().reasoningContent!!
        assertEquals(ProviderClient.MAX_STREAM_REASONING_CHARS - 1, reasoning.length)
        assertTrue(!Character.isSurrogate(reasoning.last()))
    }
}
