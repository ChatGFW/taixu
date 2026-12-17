package top.wkbin.taixu.harness.gemini

import java.io.EOFException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.ApiFunctionCall
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ApiProtocol
import top.wkbin.taixu.harness.ApiToolCall
import top.wkbin.taixu.harness.GoogleExtraContent
import top.wkbin.taixu.harness.LlmOutputLimitException
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ProtocolInference
import top.wkbin.taixu.harness.ReasoningEffort
import top.wkbin.taixu.harness.ReasoningMode
import top.wkbin.taixu.harness.ToolCallExtraContent
import top.wkbin.taixu.harness.diagnostics.PromptCacheBoundary

class GeminiApiTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `protocol inference keeps legacy v1beta openai compat as OPENAI and native v1beta as GEMINI`() {
        assertEquals(
            ApiProtocol.OPENAI,
            ProtocolInference.inferApiProtocol("https://generativelanguage.googleapis.com/v1beta/openai", "gemini"),
        )
        assertEquals(
            ApiProtocol.GEMINI,
            ProtocolInference.inferApiProtocol("https://generativelanguage.googleapis.com/v1beta", "gemini_native"),
        )
        assertEquals(
            ApiProtocol.ANTHROPIC,
            ProtocolInference.inferApiProtocol("https://api.anthropic.com/v1", "anthropic"),
        )
    }

    @Test
    fun `schema projector strips forbidden keys and flattens nullable union`() {
        val raw = buildJsonObject {
            put("\$schema", "https://json-schema.org/draft/2020-12/schema")
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put("name", buildJsonObject { put("type", buildJsonArray { add(JsonPrimitive("string")); add(JsonPrimitive("null")) }) })
                    put(
                        "mode",
                        buildJsonObject {
                            put(
                                "anyOf",
                                buildJsonArray {
                                    add(buildJsonObject { put("type", "string") })
                                    add(buildJsonObject { put("type", "null") })
                                },
                            )
                        },
                    )
                },
            )
        }
        val projected = GeminiToolSchemaProjector.project(raw)
        assertFalse(projected.containsKey("\$schema"))
        assertFalse(projected.containsKey("additionalProperties"))
        val props = projected["properties"]!!.jsonObject
        assertEquals("string", props["name"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("true", props["name"]!!.jsonObject["nullable"]!!.jsonPrimitive.content)
        assertEquals("true", props["mode"]!!.jsonObject["nullable"]!!.jsonPrimitive.content)
    }

    @Test
    fun `streams thoughtSignature and replays it in follow-up turn with x-goog-api-key`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sse = """
                data: {"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"thinking step","thoughtSignature":"sig_from_thought"}]}}]}

                data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"read","args":{"path":"README.md"}}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":5,"thoughtsTokenCount":4,"cachedContentTokenCount":3}}

            """.trimIndent()
            server.enqueue(MockResponse().setBody(sse))

            val model = ModelConfig(
                name = "Gemini Native",
                provider = "gemini_native",
                model = "models/gemini-3-flash-preview",
                baseUrl = server.url("/v1beta").toString(),
                apiKey = "AIzaTestKey",
                protocol = ApiProtocol.GEMINI,
                reasoningMode = ReasoningMode.ENABLED,
                reasoningEffort = ReasoningEffort.HIGH,
            )
            val api = GeminiApi(OkHttpClient(), json)
            val thoughts = StringBuilder()
            val res = api.chatStream(
                model,
                listOf(
                    ApiMessage("system", "sys\n${PromptCacheBoundary.DYNAMIC_MARKER}\ndyn"),
                    ApiMessage("user", "read readme"),
                ),
                onReasoning = { thoughts.append(it) },
                onDelta = {},
            )

            assertEquals("thinking step", thoughts.toString())
            assertEquals(1, res.toolCalls.size)
            assertEquals("sig_from_thought", res.toolCalls.single().thoughtSignature)
            assertEquals(12L, res.usage.inputTokens)
            assertEquals(3L, res.usage.cacheReadTokens)

            val firstReq = server.takeRequest()
            assertEquals("/v1beta/models/gemini-3-flash-preview:streamGenerateContent?alt=sse", firstReq.path)
            assertEquals("AIzaTestKey", firstReq.getHeader("x-goog-api-key"))
            val bodyJson = json.parseToJsonElement(firstReq.body.readUtf8()).jsonObject
            assertFalse(bodyJson["systemInstruction"].toString().contains(PromptCacheBoundary.DYNAMIC_MARKER))
            val thinkingCfg = bodyJson["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
            assertEquals("HIGH", thinkingCfg["thinkingLevel"]!!.jsonPrimitive.content)
            assertNull(thinkingCfg["thinkingBudget"])

            server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"role":"model","parts":[{"text":"all good"}]}}]}"""))
            val model25 = model.copy(model = "gemini-2.5-flash", reasoningEffort = ReasoningEffort.LOW)
            val replayRes = api.chat(
                model25,
                listOf(
                    ApiMessage("user", "go"),
                    ApiMessage(
                        role = "assistant",
                        content = null,
                        tool_calls = listOf(
                            ApiToolCall(
                                id = "call_0",
                                function = ApiFunctionCall("read", """{"path":"README.md"}"""),
                                extra_content = ToolCallExtraContent(GoogleExtraContent("sig_from_thought")),
                            ),
                        ),
                    ),
                    ApiMessage("tool", "readme content", tool_call_id = "call_0"),
                ),
            )
            assertEquals("all good", replayRes.content)
            val replayReq = server.takeRequest()
            assertEquals("/v1beta/models/gemini-2.5-flash:generateContent", replayReq.path)
            val replayJson = json.parseToJsonElement(replayReq.body.readUtf8()).jsonObject
            assertEquals(
                1024,
                replayJson["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.content.toInt(),
            )
            val modelParts = replayJson["contents"]!!.jsonArray[1].jsonObject["parts"]!!.jsonArray
            assertEquals("sig_from_thought", modelParts[0].jsonObject["thoughtSignature"]!!.jsonPrimitive.content)
            val fnResp = replayJson["contents"]!!.jsonArray[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
            assertNotNull(fnResp)
            assertEquals("read", fnResp["name"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `merges adjacent same-role turns drops unsupported schema keys and enforces finishReason`() = runBlocking {
        val raw = buildJsonObject {
            put("\$ref", "#/defs/Foo")
            put("type", "object")
            put("exclusiveMinimum", 0)
            put("const", "fixed")
        }
        val projected = GeminiToolSchemaProjector.project(raw)
        assertFalse(projected.containsKey("\$ref"))
        assertFalse(projected.containsKey("exclusiveMinimum"))
        assertFalse(projected.containsKey("properties"))
        assertEquals("fixed", projected["enum"]!!.jsonArray[0].jsonPrimitive.content)

        val pro25Disabled = ModelConfig("G25Pro", "gemini_native", "gemini-2.5-pro", "https://generativelanguage.googleapis.com/v1beta", "k", reasoningMode = ReasoningMode.DISABLED)
        assertEquals(128, GeminiRequestBuilder.buildThinkingConfig(pro25Disabled)!!["thinkingBudget"]!!.jsonPrimitive.content.toInt())
        val flash20 = ModelConfig("G20", "gemini_native", "gemini-2.0-flash", "https://generativelanguage.googleapis.com/v1beta", "k", reasoningMode = ReasoningMode.ENABLED)
        assertNull(GeminiRequestBuilder.buildThinkingConfig(flash20))

        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"role":"model","parts":[{"text":"partial"}]},"finishReason":"MAX_TOKENS"}]}"""))
            server.enqueue(MockResponse().setBody("data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"half\"}]}}]}\n\n"))
            server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"role":"model","parts":[{"text":"ok"}]}}]}"""))

            val api = GeminiApi(OkHttpClient(), json)
            val model = ModelConfig("G", "gemini_native", "gemini-2.5-flash", server.url("/v1beta").toString(), "k", protocol = ApiProtocol.GEMINI)

            val limitErr = runCatching { api.chat(model, listOf(ApiMessage("user", "hi"))) }.exceptionOrNull()
            assertTrue(limitErr is LlmOutputLimitException)

            val eofErr = runCatching { api.chatStream(model, listOf(ApiMessage("user", "hi"))) {} }.exceptionOrNull()
            assertTrue(eofErr is EOFException)

            api.chat(
                model,
                listOf(
                    ApiMessage("user", "go"),
                    ApiMessage("assistant", null, tool_calls = listOf(ApiToolCall(id = "c1", function = ApiFunctionCall("read", "{}"), extra_content = ToolCallExtraContent(GoogleExtraContent("rs_foreign"))))),
                    ApiMessage("tool", "tool output", tool_call_id = "c1"),
                    ApiMessage("user", "attached image text"),
                ),
            )
            server.takeRequest(); server.takeRequest()
            val mergedReq = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val contents = mergedReq["contents"]!!.jsonArray
            assertEquals(3, contents.size)
            assertEquals("user", contents[2].jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals(2, contents[2].jsonObject["parts"]!!.jsonArray.size)
            assertNull(contents[1].jsonObject["parts"]!!.jsonArray[0].jsonObject["thoughtSignature"])
        }
    }
}
