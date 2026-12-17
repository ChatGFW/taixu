package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.wkbin.taixu.harness.diagnostics.PromptCacheBoundary

class ResponsesPromptCacheKeyTest {

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `responsesPromptCacheKey always hashes session id with sha256 and stays within 64 chars`() {
        assertNull(responsesPromptCacheKey(null))
        assertNull(responsesPromptCacheKey("   "))

        val shortKey = responsesPromptCacheKey("session-123")
        assertNotNull(shortKey)
        assertTrue(shortKey!!.startsWith("taixu:"))
        assertFalse("Must never leak raw session id", shortKey.contains("session-123"))
        assertTrue(shortKey.length <= 64)
        assertEquals(shortKey, responsesPromptCacheKey("session-123"))

        val longKey = responsesPromptCacheKey("会话-" + "x".repeat(120))
        assertTrue(longKey!!.startsWith("taixu:"))
        assertTrue(longKey.length <= 64)
        assertEquals(longKey, responsesPromptCacheKey("会话-" + "x".repeat(120)))
    }

    @Test
    fun `provider transport injects hashed prompt_cache_key for official hosts only when caching enabled`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"object":"response","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"ok"}]}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"object":"response","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"ok"}]}]}""",
            ),
        )
        val redirectOfficialClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            chain.proceed(req.newBuilder().url(server.url(req.url.encodedPath)).build())
        }.build()
        val transport = ProviderTransport(redirectOfficialClient, json)
        val officialModel = ModelConfig(
            name = "测试",
            provider = "OpenAI",
            model = "gpt-5",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-test",
            responseApiEnabled = true,
        )

        transport.chat(
            model = officialModel,
            messages = listOf(
                ApiMessage(
                    role = "system",
                    content = "静态规则${PromptCacheBoundary.DYNAMIC_MARKER}动态尾巴",
                ),
                ApiMessage(role = "user", content = "你好"),
            ),
            sessionKey = "sess-abc-42",
        )

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(responsesPromptCacheKey("sess-abc-42"), body["prompt_cache_key"]?.jsonPrimitive?.content)
        val instructions = body["instructions"]?.jsonPrimitive?.content.orEmpty()
        assertFalse(instructions.contains(PromptCacheBoundary.DYNAMIC_MARKER))
        assertTrue(instructions.contains("静态规则"))
        assertTrue(instructions.contains("动态尾巴"))

        // 非官方网关或关闭 promptCachingEnabled 时不注入 prompt_cache_key
        val thirdPartyModel = officialModel.copy(baseUrl = server.url("/v1").toString().removeSuffix("/"))
        transport.chat(thirdPartyModel, listOf(ApiMessage("user", "hi")), sessionKey = "sess-abc-42")
        val proxyBody = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertNull(proxyBody["prompt_cache_key"])
    }

    @Test
    fun `chat completions strips dynamic boundary marker from system messages`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""))
        val transport = ProviderTransport(OkHttpClient(), json)
        val model = ModelConfig(
            name = "测试",
            provider = "OpenAI",
            model = "gpt-4o",
            baseUrl = server.url("/v1").toString().removeSuffix("/"),
            apiKey = "sk-test",
            responseApiEnabled = false,
        )

        transport.chat(
            model = model,
            messages = listOf(
                ApiMessage(role = "system", content = "head${PromptCacheBoundary.DYNAMIC_MARKER}tail"),
                ApiMessage(role = "user", content = "hi"),
            ),
            sessionKey = "sess-chat-1",
        )

        val raw = server.takeRequest().body.readUtf8()
        assertFalse(raw.contains(PromptCacheBoundary.DYNAMIC_MARKER))
        assertTrue(raw.contains("head\\n\\ntail"))
    }
}
