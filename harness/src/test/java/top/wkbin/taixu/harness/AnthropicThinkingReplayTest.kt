package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AnthropicThinkingReplayTest {
    @Test fun `pause continuation carries full signed and redacted blocks before visible text`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = AnthropicApi(OkHttpClient(), Json)
            val model = ModelConfig(name = "test", provider = "anthropic", model = "test",
                baseUrl = server.url("/v1").toString(), apiKey = "test", protocol = ApiProtocol.ANTHROPIC)
            fun stream(vararg events: String) = MockResponse().setBody(events.joinToString("") { "data: $it\n\n" })
            server.enqueue(stream(
                """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"first"}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig"}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"nature"}}""",
                """{"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"opaque"}}""",
                """{"type":"message_delta","delta":{"stop_reason":"pause_turn"}}""",
                """{"type":"message_stop"}""",
            ))
            server.enqueue(stream(
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"done"}}""",
                """{"type":"message_stop"}""",
            ))
            val result = api.chatStream(model, listOf(ApiMessage("user", "hello")), {}, {}, {})
            assertEquals("done", result.content)
            server.takeRequest()
            val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val blocks = body.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonArray
            assertEquals(Json.parseToJsonElement("""[{"type":"thinking","thinking":"first","signature":"signature"},{"type":"redacted_thinking","data":"opaque"}]"""), blocks)
            assertFalse(requireNotNull(result.anthropicThinking).matches(model.copy(apiKey = "another")))
            assertFalse(requireNotNull(result.anthropicThinking).matches(model.copy(reasoningMode = ReasoningMode.DISABLED)))
        }
    }

    @Test fun `oversized thinking blocks are dropped by capture`() {
        val model = ModelConfig(name = "test", provider = "anthropic", model = "test",
            baseUrl = "https://api.anthropic.com/v1", apiKey = "test", protocol = ApiProtocol.ANTHROPIC)
        val hugeBlock = buildJsonObject {
            put("type", "thinking")
            put("thinking", "x".repeat(AnthropicThinking.MAX_PAYLOAD_BYTES + 1024))
            put("signature", "sig")
        }
        assertNull(AnthropicThinking.capture(model, listOf(hugeBlock)))
    }

    @Test fun `empty assistant turn after thinking mismatch is omitted and beta headers merge`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = AnthropicApi(OkHttpClient(), Json { ignoreUnknownKeys = true })
            val model = ModelConfig(
                name = "test", provider = "anthropic", model = "claude-sonnet-4.6",
                baseUrl = server.url("/v1").toString(), apiKey = "key-current",
                protocol = ApiProtocol.ANTHROPIC, promptCachingEnabled = true, promptCacheTtl1h = true,
                customHeaders = "Anthropic-Beta: interleaved-thinking-2025-05-14, extended-cache-ttl-2025-04-11",
            )
            val staleThinking = AnthropicThinking.capture(
                model.copy(apiKey = "key-previous"),
                listOf(buildJsonObject { put("type", "thinking"); put("thinking", "old"); put("signature", "sig") }),
            )
            server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"ok"}]}"""))
            api.chat(
                model,
                listOf(
                    ApiMessage("user", "first"),
                    ApiMessage("assistant", content = "", anthropicThinking = staleThinking),
                    ApiMessage("user", "second"),
                ),
            )
            val request = server.takeRequest()
            assertEquals("extended-cache-ttl-2025-04-11,interleaved-thinking-2025-05-14", request.getHeader("anthropic-beta"))
            val messages = Json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("messages").jsonArray
            assertEquals(1, messages.size)
            assertEquals("user", messages.single().jsonObject.getValue("role").jsonPrimitive.content)
        }
    }

    @Test fun `message_delta updates input and cache tokens when reported at stream end`() {
        val decoder = AnthropicStreamDecoder(Json { ignoreUnknownKeys = true }, 0, {}, {}, {}, StreamBudget())
        decoder.accept("""{"type":"message_start","message":{"usage":{"input_tokens":0,"output_tokens":0}}}""")
        decoder.accept("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}""")
        decoder.accept("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"input_tokens":640,"output_tokens":32,"cache_read_input_tokens":500,"cache_creation_input_tokens":80}}""")
        decoder.accept("""{"type":"message_stop"}""")
        val usage = decoder.finish().usage
        assertEquals(640L, usage.inputTokens)
        assertEquals(32L, usage.outputTokens)
        assertEquals(500L, usage.cacheReadTokens)
        assertEquals(80L, usage.cacheWriteTokens)
    }
}
