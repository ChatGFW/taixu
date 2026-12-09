package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.session.ApiMessageProjector

class GoogleToolSignatureAndAdaptiveThinkingTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `stream decoder captures google thought_signature once per tool call`() {
        val decoder = ChatCompletionsStreamDecoder(
            json = json,
            inputTokens = 10,
            onReasoning = {},
            onToolProgress = {},
            onDelta = {},
        )
        decoder.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","extra_content":{"google":{"thought_signature":"sig_first"}},"function":{"name":"read","arguments":"{\"path\":"}}]}}]}""",
        )
        decoder.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"extra_content":{"google":{"thought_signature":"sig_overwrite"}},"function":{"arguments":"\"a.txt\"}"}}]},"finish_reason":"tool_calls"}]}""",
        )
        decoder.accept("[DONE]")

        val result = decoder.finish()
        assertEquals(1, result.toolCalls.size)
        assertEquals("sig_first", result.toolCalls.single().thoughtSignature)
    }

    @Test
    fun `google openai endpoint receives extra_content while non-google endpoints strip it`() = runBlocking {
        var googleBody: String? = null
        var openAiBody: String? = null
        val interceptingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer().also { req.body?.writeTo(it) }.readUtf8()
                if (req.url.host == "generativelanguage.googleapis.com") googleBody = buf else openAiBody = buf
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"role":"assistant","content":"done"}}]}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
            .build()

        val history = listOf(
            UserMessage("u1", 1L, "read file"),
            ToolCall(
                id = "call_1",
                createdAt = 2L,
                tool = HarnessTool.READ,
                args = buildJsonObject {},
                thoughtSignature = "opaque_google_sig",
            ),
            ToolResult("r1", 3L, "call_1", success = true, output = "ok"),
        )
        val projected = ApiMessageProjector.project(history, ToolCallMode.NATIVE, false)
        val api = ChatApi(interceptingClient, json)

        val googleModel = ModelConfig(
            name = "gemini",
            provider = "google",
            model = "gemini-2.5-pro",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            apiKey = "fake",
            pureChatMode = true,
        )
        api.chat(googleModel, projected)

        val openAiModel = googleModel.copy(
            provider = "openai",
            model = "gpt-4o",
            baseUrl = "https://api.openai.com/v1",
        )
        api.chat(openAiModel, projected)

        val googleCalls = Json.parseToJsonElement(googleBody!!).jsonObject
            .getValue("messages").jsonArray[1].jsonObject.getValue("tool_calls").jsonArray[0].jsonObject
        assertEquals(
            "opaque_google_sig",
            googleCalls.getValue("extra_content").jsonObject
                .getValue("google").jsonObject
                .getValue("thought_signature").jsonPrimitive.content,
        )

        val openAiCalls = Json.parseToJsonElement(openAiBody!!).jsonObject
            .getValue("messages").jsonArray[1].jsonObject.getValue("tool_calls").jsonArray[0].jsonObject
        assertFalse(openAiCalls.containsKey("extra_content"))
    }

    @Test
    fun `anthropic official opus 5_5 and 4_7 use adaptive thinking and omit sampling params`() = runBlocking {
        var requestBody: String? = null
        val interceptingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                requestBody = Buffer().also { req.body?.writeTo(it) }.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"id":"msg_1","type":"message","role":"assistant","content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
            .build()

        val officialOpus55 = ModelConfig(
            name = "opus55",
            provider = "anthropic",
            model = "claude-opus-5-5",
            baseUrl = "https://api.anthropic.com/v1",
            apiKey = "fake",
            temperature = 0.7f,
            topP = 0.9f,
            maxTokens = 1024,
            reasoningMode = ReasoningMode.ENABLED,
            reasoningEffort = ReasoningEffort.MAX,
            pureChatMode = true,
        )
        AnthropicApi(interceptingClient, json).chat(officialOpus55, listOf(ApiMessage("user", "hi")))

        val wire = Json.parseToJsonElement(requestBody!!).jsonObject
        assertEquals("adaptive", wire.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("summarized", wire.getValue("thinking").jsonObject.getValue("display").jsonPrimitive.content)
        assertEquals("max", wire.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
        assertFalse(wire.containsKey("temperature"))
        assertFalse(wire.containsKey("top_p"))

        // Proxy/gateway or older model keeps budget_tokens instead of adaptive thinking
        val gatewayOpus = officialOpus55.copy(baseUrl = "https://proxy.example.com/v1", maxTokens = 8192)
        val gatewayThinking = ReasoningAdapter.anthropicThinking(gatewayOpus, 8192)!!
        assertEquals("enabled", gatewayThinking.getValue("type").jsonPrimitive.content)
        assertNull(ReasoningAdapter.anthropicOutputConfig(gatewayOpus))
    }
}
