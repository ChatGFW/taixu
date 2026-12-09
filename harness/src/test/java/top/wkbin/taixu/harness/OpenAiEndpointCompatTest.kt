package top.wkbin.taixu.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiEndpointCompatTest {
    @Test
    fun `google openai endpoint disables store and enables thought signatures`() {
        val caps = OpenAiEndpointCompat.detect(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/",
            provider = "google",
            modelName = "gemini-2.5-pro",
        )
        assertFalse(caps.supportsStore)
        assertTrue(caps.googleToolSignatures)
        assertTrue(caps.supportsDeveloperRole)
        assertTrue(caps.supportsReasoningEffort)

        assertFalse(
            OpenAiEndpointCompat.isGoogleOpenAiEndpoint("https://generativelanguage.googleapis.com:8443/v1beta/openai"),
        )
    }

    @Test
    fun `mistral native endpoint disables store`() {
        val caps = OpenAiEndpointCompat.detect("https://api.mistral.ai/v1")
        assertFalse(caps.supportsStore)
        assertFalse(caps.supportsDeveloperRole)
        assertFalse(caps.googleToolSignatures)

        assertFalse(OpenAiEndpointCompat.isMistralNativeEndpoint("http://api.mistral.ai/v1"))
    }

    @Test
    fun `dashscope endpoints disable developer role across compat, regional maas, and coding hosts`() {
        val validUrls = listOf(
            "https://dashscope.aliyuncs.com/compatible-mode/v1",
            "https://dashscope-intl.aliyuncs.com/compatible-mode/v1/",
            "https://cn-hongkong.dashscope.aliyuncs.com/compatible-mode/v1",
            "https://maas.qianwenaiapi.com/compatible-mode/v1",
            "https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1",
            "https://us-east.cn-shanghai.maas.aliyuncs.com/compatible-mode/v1",
            "https://coding.dashscope.aliyuncs.com/v1",
            "https://coding-intl.dashscope.aliyuncs.com/v1/",
        )
        for (url in validUrls) {
            assertTrue("Expected DashScope match for $url", OpenAiEndpointCompat.isDashScopeOpenAiEndpoint(url))
            val caps = OpenAiEndpointCompat.detect(url)
            assertFalse("Expected supportsDeveloperRole=false for $url", caps.supportsDeveloperRole)
            assertEquals("system", OpenAiEndpointCompat.systemMessageRole(url, preferDeveloper = true))
        }

        // Custom port or non-matching path stays unaffected
        assertFalse(OpenAiEndpointCompat.isDashScopeOpenAiEndpoint("https://dashscope.aliyuncs.com:8443/compatible-mode/v1"))
        assertFalse(OpenAiEndpointCompat.isDashScopeOpenAiEndpoint("https://dashscope.aliyuncs.com/v2"))
    }

    @Test
    fun `openrouter gates developer role to openai and anthropic models`() {
        assertFalse(
            OpenAiEndpointCompat.detect("https://openrouter.ai/api/v1", modelName = "meta-llama/llama-3.3-70b")
                .supportsDeveloperRole,
        )
        assertTrue(
            OpenAiEndpointCompat.detect("https://openrouter.ai/api/v1", modelName = "anthropic/claude-sonnet-4")
                .supportsDeveloperRole,
        )
        assertTrue(
            OpenAiEndpointCompat.detect("https://openrouter.ai/api/v1", modelName = "openai/o3")
                .supportsDeveloperRole,
        )

        val official = OpenAiEndpointCompat.detect("https://api.openai.com/v1")
        assertTrue(official.supportsStore)
        assertTrue(official.supportsDeveloperRole)
        assertTrue(official.supportsReasoningEffort)
        assertEquals("developer", OpenAiEndpointCompat.systemMessageRole("https://api.openai.com/v1", preferDeveloper = true))
    }
}
