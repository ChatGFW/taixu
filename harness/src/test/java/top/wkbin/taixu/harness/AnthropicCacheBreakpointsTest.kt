package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AnthropicCacheBreakpointsTest {

    private lateinit var server: MockWebServer
    private lateinit var api: AnthropicApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = AnthropicApi(OkHttpClient(), Json { ignoreUnknownKeys = true })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun cachingModel(): ModelConfig = ModelConfig(
        name = "Claude",
        provider = "Anthropic",
        model = "claude-sonnet-4-5",
        baseUrl = server.url("/v1").toString().removeSuffix("/"),
        apiKey = "sk-ant-test",
        protocol = ApiProtocol.ANTHROPIC,
        promptCachingEnabled = true,
    )

    @Test
    fun `tool_result merged with transient image puts cache_control on tool_result not image`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"ok"}]}"""))
        api.chat(
            cachingModel(),
            listOf(
                ApiMessage(role = "system", content = "sys"),
                ApiMessage(role = "user", content = "看下截图"),
                ApiMessage(
                    role = "assistant",
                    content = null,
                    tool_calls = listOf(
                        ApiToolCall(id = "t1", function = ApiFunctionCall("read", """{"path":"a.png"}""")),
                    ),
                ),
                ApiMessage(role = "tool", content = "图片已读取", tool_call_id = "t1"),
                ApiMessage(
                    role = "user",
                    content = "[read 工具读取的图片]",
                    imageUrls = listOf("data:image/png;base64,AAAA"),
                ),
            ),
        )

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val lastUserBlocks = body.getValue("messages").jsonArray.last().jsonObject
            .getValue("content").jsonArray.map { it.jsonObject }
        val toolResult = lastUserBlocks.first { it["type"]?.jsonPrimitive?.content == "tool_result" }
        val imageBlock = lastUserBlocks.first { it["type"]?.jsonPrimitive?.content == "image" }
        assertTrue(toolResult.containsKey("cache_control"))
        assertFalse(imageBlock.containsKey("cache_control"))
    }

    @Test
    fun `penultimate real user with image places cache_control on text block not image`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"content":[{"type":"text","text":"ok"}]}"""))
        api.chat(
            cachingModel(),
            listOf(
                ApiMessage(role = "system", content = "sys"),
                ApiMessage(
                    role = "user",
                    content = "分析图",
                    imageUrls = listOf("data:image/png;base64,AAAA"),
                ),
                ApiMessage(role = "assistant", content = "已分析"),
                ApiMessage(role = "user", content = "继续"),
            ),
        )

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val firstUserBlocks = body.getValue("messages").jsonArray[0].jsonObject
            .getValue("content").jsonArray.map { it.jsonObject }
        val textBlock = firstUserBlocks.first { it["type"]?.jsonPrimitive?.content == "text" }
        val imageBlock = firstUserBlocks.first { it["type"]?.jsonPrimitive?.content == "image" }
        assertTrue(textBlock.containsKey("cache_control"))
        assertFalse(imageBlock.containsKey("cache_control"))
    }
}
