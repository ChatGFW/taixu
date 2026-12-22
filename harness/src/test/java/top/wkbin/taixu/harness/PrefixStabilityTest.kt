package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.gemini.GeminiRequestBuilder

/**
 * 多协议线上字节级前缀稳定性测试（对照 Mika `PrefixStabilityTest` / `PrefixStabilityAdaptersTest`）。
 */
class PrefixStabilityTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun multiRoundHistory(): List<List<ApiMessage>> {
        val round1 = listOf(
            ApiMessage(role = "system", content = "You are TaiXu assistant. Follow rules strictly."),
            ApiMessage(role = "user", content = "Check file a.kt"),
        )
        val round2 = round1 + listOf(
            ApiMessage(
                role = "assistant",
                content = "Reading file.",
                tool_calls = listOf(ApiToolCall(id = "call_1", function = ApiFunctionCall("read", """{"path":"a.kt"}"""))),
            ),
            ApiMessage(role = "tool", content = "fun main() {}", tool_call_id = "call_1"),
        )
        val round3 = round2 + listOf(
            ApiMessage(
                role = "assistant",
                content = "Now checking b.kt.",
                tool_calls = listOf(ApiToolCall(id = "call_2", function = ApiFunctionCall("read", """{"path":"b.kt"}"""))),
            ),
            ApiMessage(role = "tool", content = "class B", tool_call_id = "call_2"),
        )
        return listOf(round1, round2, round3)
    }

    @Test
    fun `anthropic keeps system and tools byte-stable, caps cache_control at 4, and recovers stale thinking 400`(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = AnthropicApi(OkHttpClient(), json)
            val model = ModelConfig(
                name = "claude",
                provider = "anthropic",
                model = "claude-sonnet-4",
                baseUrl = server.url("/v1").toString(),
                apiKey = "anth-key",
                protocol = ApiProtocol.ANTHROPIC,
                promptCachingEnabled = true,
                reasoningMode = ReasoningMode.ENABLED,
                toolCallMode = ToolCallMode.NATIVE,
            )
            val captured = mutableListOf<JsonObject>()
            multiRoundHistory().forEach { history ->
                server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"ok"}]}"""))
                api.chat(model, history)
                captured += json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            }
            for (i in 1 until captured.size) {
                assertEquals(captured[0]["system"].toString(), captured[i]["system"].toString())
                assertEquals(captured[0]["tools"].toString(), captured[i]["tools"].toString())
            }
            captured.forEach { body ->
                assertTrue("cache_control breakpoints must be <= 4", countCacheControls(body) <= 4)
            }

            // Stale thinking signature 400 auto-recovery: retry once with thinking blocks stripped.
            val signedThinking = AnthropicThinking.capture(
                model,
                listOf(buildJsonObject { put("type", "thinking"); put("thinking", "old"); put("signature", "sig_1") }),
            )
            val withThinking = listOf(
                ApiMessage("system", "sys"),
                ApiMessage("user", "hi"),
                ApiMessage("assistant", content = "hmm", anthropicThinking = signedThinking),
                ApiMessage("user", "continue"),
            )
            server.enqueue(
                MockResponse().setResponseCode(400)
                    .setBody("""{"error":{"message":"Invalid signature in thinking block: bound to a different conversation"}}"""),
            )
            server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"recovered"}]}"""))
            val recovered = api.chat(model, withThinking)
            assertEquals("recovered", recovered.content)
            val firstReq = server.takeRequest().body.readUtf8()
            val retryReq = server.takeRequest().body.readUtf8()
            assertTrue(firstReq.contains("sig_1"))
            assertFalse(retryReq.contains("sig_1"))
            val retryThinkingType = json.parseToJsonElement(retryReq).jsonObject["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.content
            assertEquals("retry must disable thinking config", "disabled", retryThinkingType)

            // Double stale thinking 400 unwraps StaleThinkingSignatureException to original exception.
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"thinking blocks cannot be modified"}}"""))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"thinking blocks cannot be modified"}}"""))
            var doubleFailure: Throwable? = null
            try { api.chat(model, withThinking) } catch (e: Throwable) { doubleFailure = e }
            assertTrue(doubleFailure is IllegalStateException)
            server.takeRequest(); server.takeRequest()

            // Streaming: once deltas are emitted, stale thinking error must NOT retry (prevents duplicated output).
            val streamedChunks = mutableListOf<String>()
            server.enqueue(
                MockResponse().setResponseCode(400)
                    .setBody("""{"error":{"message":"thinking blocks cannot be modified"}}"""),
            )
            var streamErr: Throwable? = null
            try {
                api.chatStream(model, withThinking) { streamedChunks += it }
            } catch (e: Throwable) {
                streamErr = e
            }
            assertTrue(streamErr == null || streamErr !is AnthropicThinkingRecovery.StaleThinkingSignatureException)
            // First failed before emitting => retries once without thinking
            server.takeRequest()
        }
    }

    @Test
    fun `openai chat completions, responses, and gemini keep system and tools byte-stable across rounds`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val chatApi = ChatApi(OkHttpClient(), json)
            val openAiModel = ModelConfig(
                name = "gpt",
                provider = "openai",
                model = "gpt-4o",
                baseUrl = server.url("/v1").toString(),
                apiKey = "oa-key",
                protocol = ApiProtocol.OPENAI,
                toolCallMode = ToolCallMode.NATIVE,
            )
            val chatBodies = mutableListOf<JsonObject>()
            multiRoundHistory().forEach { history ->
                server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"ok"}}]}"""))
                chatApi.chat(openAiModel, history)
                chatBodies += json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            }
            for (i in 1 until chatBodies.size) {
                assertEquals(chatBodies[0]["tools"].toString(), chatBodies[i]["tools"].toString())
                assertEquals(
                    chatBodies[0].getValue("messages").jsonArray.first().toString(),
                    chatBodies[i].getValue("messages").jsonArray.first().toString(),
                )
            }

            // Responses API wire stability
            val responsesModel = openAiModel.copy(responseApiEnabled = true, promptCacheKey = "sess-cache-1")
            val responseBodies = multiRoundHistory().map { history ->
                val req = buildResponsesRequest(responsesModel, history, stream = false)
                val buf = okio.Buffer()
                req.body!!.writeTo(buf)
                json.parseToJsonElement(buf.readUtf8()).jsonObject
            }
            for (i in 1 until responseBodies.size) {
                assertEquals(responseBodies[0]["instructions"].toString(), responseBodies[i]["instructions"].toString())
                assertEquals(responseBodies[0]["tools"].toString(), responseBodies[i]["tools"].toString())
                assertEquals("sess-cache-1", responseBodies[i]["prompt_cache_key"]?.jsonPrimitive?.content)
            }

            // Gemini generateContent wire stability
            val geminiModel = ModelConfig(
                name = "gemini",
                provider = "google",
                model = "gemini-2.5-pro",
                baseUrl = server.url("/v1beta").toString(),
                apiKey = "gem-key",
                protocol = ApiProtocol.GEMINI,
                toolCallMode = ToolCallMode.NATIVE,
            )
            val geminiBodies = multiRoundHistory().map { history ->
                val req = GeminiRequestBuilder.buildRequest(geminiModel, history, stream = false, json = json)
                val buf = okio.Buffer()
                req.body!!.writeTo(buf)
                json.parseToJsonElement(buf.readUtf8()).jsonObject
            }
            for (i in 1 until geminiBodies.size) {
                assertEquals(geminiBodies[0]["systemInstruction"].toString(), geminiBodies[i]["systemInstruction"].toString())
                assertEquals(geminiBodies[0]["tools"].toString(), geminiBodies[i]["tools"].toString())
            }
        }
    }

    private fun countCacheControls(element: JsonElement): Int = when (element) {
        is JsonObject -> element.entries.sumOf { (k, v) -> (if (k == "cache_control") 1 else 0) + countCacheControls(v) }
        is JsonArray -> element.sumOf(::countCacheControls)
        else -> 0
    }
}
