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
        }
    }
}
