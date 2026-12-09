package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CumulativeUsageAndReplayTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `chat completions decoder merges sparse usage chunks within same response`() {
        val decoder = ChatCompletionsStreamDecoder(
            json = json,
            inputTokens = 0,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
        )
        decoder.accept(
            """{"id":"chatcmpl-1","choices":[{"delta":{"content":"hi"}}],"usage":{"prompt_tokens":100,"prompt_tokens_details":{"cached_tokens":40},"prompt_cache_miss_tokens":60}}""",
        )
        decoder.accept(
            """{"id":"chatcmpl-1","choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"completion_tokens":25,"completion_tokens_details":{"reasoning_tokens":7},"cached_tokens":50}}""",
        )
        decoder.accept("[DONE]")

        val result = decoder.finish()
        assertEquals(100L, result.usage.inputTokens)
        assertEquals(25L, result.usage.outputTokens)
        assertEquals(7L, result.usage.reasoningTokens)
        assertEquals(50L, result.usage.cacheReadTokens)
        assertEquals(60L, result.usage.cacheWriteTokens)
    }

    @Test
    fun `responses decoder accumulates usage across created in_progress and sparse completed`() {
        val model = ModelConfig(
            name = "test",
            provider = "OpenAI",
            model = "gpt-5",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-test",
            responseApiEnabled = true,
        )
        val decoder = ResponsesStreamDecoder(
            json = json,
            model = model,
            inputTokens = 0,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
        )
        decoder.accept(
            """{"type":"response.created","response":{"id":"resp-1","usage":{"input_tokens":320,"input_tokens_details":{"cached_tokens":128,"cache_write_tokens":32}}}}""",
        )
        decoder.accept("""{"type":"response.output_text.delta","delta":"done"}""")
        decoder.accept(
            """{"type":"response.completed","response":{"id":"resp-1","status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"done"}]}],"usage":{"output_tokens":44,"output_tokens_details":{"reasoning_tokens":12}}}}""",
        )

        val result = decoder.finish()
        assertEquals(320L, result.usage.inputTokens)
        assertEquals(44L, result.usage.outputTokens)
        assertEquals(12L, result.usage.reasoningTokens)
        assertEquals(128L, result.usage.cacheReadTokens)
        assertEquals(32L, result.usage.cacheWriteTokens)
    }

    @Test
    fun `anthropic stream decoder accepts independent zero or updated token counters in message_delta`() {
        val decoder = AnthropicStreamDecoder(
            json = json,
            inputTokens = 0,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
            budget = StreamBudget(),
        )
        decoder.accept(
            """{"type":"message_start","message":{"usage":{"input_tokens":500,"output_tokens":1,"cache_read_input_tokens":200,"cache_creation_input_tokens":50}}}""",
        )
        decoder.accept(
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}""",
        )
        decoder.accept(
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"input_tokens":540,"output_tokens":18,"cache_read_input_tokens":0}}""",
        )
        decoder.accept("""{"type":"message_stop"}""")

        val result = decoder.finish()
        assertEquals(540L, result.usage.inputTokens)
        assertEquals(18L, result.usage.outputTokens)
        assertEquals(0L, result.usage.cacheReadTokens)
        assertEquals(50L, result.usage.cacheWriteTokens)
    }

    @Test
    fun `blank tool name is normalized across mapper responses and anthropic replay`() = runBlocking {
        // 1) HarnessApiMapper ignores blank rawToolName
        val mapped = HarnessApiMapper.toApiMessage(
            ToolCall(
                id = "tc1",
                createdAt = 1L,
                tool = HarnessTool.BASE,
                args = buildJsonObject { put("cmd", "echo") },
                rawToolName = "   ",
            ),
        )
        assertEquals("base", mapped.tool_calls!!.single().function.name)

        val blankToolMessages = listOf(
            ApiMessage(role = "user", content = "run"),
            ApiMessage(
                role = "assistant",
                content = null,
                tool_calls = listOf(
                    ApiToolCall(
                        id = "tc_blank",
                        function = ApiFunctionCall(name = "", arguments = "{}"),
                    ),
                ),
            ),
            ApiMessage(role = "tool", content = "done", tool_call_id = "tc_blank"),
        )

        // 2) ResponsesRequestBuilder normalizes empty tool name to "unknown"
        val responsesReq = buildResponsesRequest(
            model = ModelConfig(
                name = "resp",
                provider = "OpenAI",
                model = "gpt-5",
                baseUrl = "https://api.openai.com/v1",
                apiKey = "sk-test",
                responseApiEnabled = true,
                pureChatMode = true,
            ),
            messages = blankToolMessages,
            stream = false,
        )
        val responsesBody = Buffer().also { responsesReq.body!!.writeTo(it) }.readUtf8()
        assertTrue(responsesBody.contains(""""name":"unknown""""))
        assertFalse(responsesBody.contains(""""name":"" """))

        // 3) AnthropicApi normalizes empty tool_use name to "unknown"
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"ok"}]}"""))
            val api = AnthropicApi(OkHttpClient(), json)
            api.chat(
                ModelConfig(
                    name = "claude",
                    provider = "Anthropic Claude",
                    model = "claude-sonnet-4.6",
                    baseUrl = server.url("/v1").toString().removeSuffix("/"),
                    apiKey = "sk-ant-test",
                    protocol = ApiProtocol.ANTHROPIC,
                    pureChatMode = true,
                ),
                blankToolMessages,
            )
            val sentBody = server.takeRequest().body.readUtf8()
            assertTrue(sentBody.contains(""""name":"unknown""""))
        } finally {
            server.shutdown()
        }
    }
}
