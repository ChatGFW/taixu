package top.wkbin.taixu.core.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import top.wkbin.taixu.core.common.text.safeTake
import top.wkbin.taixu.core.network.withOpenCodeSessionHeaders

class AgentModelConnectionTester(private val http: OkHttpClient, private val external: ExternalProviderProbe? = null) {
    suspend fun test(
        baseUrl: String,
        model: String,
        apiKey: String?,
        useResponsesApi: Boolean = false,
        protocol: ProviderProtocol = ProviderProtocol.OPENAI,
        providerName: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        disableRedirects: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        if (providerName?.startsWith("plugin.") == true) {
            require(apiKey.isNullOrBlank()) { "外部 Provider 请在插件内配置凭据" }
            requireNotNull(external) { "外部 Provider 尚未接入" }.test(providerName, model.ifBlank { "plugin-default" })
            return@withContext
        }
        val cleanBaseUrl = ProviderEndpointPolicy.normalizeUrl(baseUrl)
        require(cleanBaseUrl.isNotBlank() && ProviderEndpointPolicy.isSafeBaseUrl(cleanBaseUrl)) { "Base URL 不安全或为空" }
        val effectiveHttp = if (disableRedirects) {
            http.newBuilder().followRedirects(false).followSslRedirects(false).build()
        } else {
            http
        }
        val isGemini = protocol == ProviderProtocol.GEMINI ||
            (cleanBaseUrl.contains("generativelanguage.googleapis.com") && !cleanBaseUrl.contains("/openai"))
        val isAnthropic = !isGemini && (protocol == ProviderProtocol.ANTHROPIC ||
            cleanBaseUrl.trimEnd('/').contains("api.anthropic.com") ||
            providerName?.contains("anthropic", ignoreCase = true) == true ||
            providerName?.contains("claude", ignoreCase = true) == true)
        if (model.isBlank()) {
            testModelCatalog(effectiveHttp, cleanBaseUrl, apiKey, isAnthropic, isGemini, extraHeaders)
        } else if (isGemini) {
            testGemini(effectiveHttp, cleanBaseUrl, model, apiKey, extraHeaders)
        } else if (isAnthropic) {
            testAnthropic(effectiveHttp, cleanBaseUrl, model, apiKey, extraHeaders)
        } else if (useResponsesApi) {
            testResponses(effectiveHttp, cleanBaseUrl, model, apiKey, extraHeaders)
        } else {
            testOpenAi(effectiveHttp, cleanBaseUrl, model, apiKey, extraHeaders)
        }
    }

    private fun testModelCatalog(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String?,
        isAnthropic: Boolean,
        isGemini: Boolean,
        extraHeaders: Map<String, String>,
    ) {
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/models")
            .apply {
                extraHeaders.forEach { (k, v) -> header(k, v) }
                if (isGemini) {
                    if (!apiKey.isNullOrBlank()) header("x-goog-api-key", apiKey)
                } else if (isAnthropic) {
                    header("anthropic-version", "2023-06-01")
                    if (!apiKey.isNullOrBlank()) header("x-api-key", apiKey)
                } else if (!apiKey.isNullOrBlank()) {
                    header("Authorization", "Bearer $apiKey")
                }
            }
            .get()
            .build()
        client.newCall(request.withOpenCodeSessionHeaders()).execute().use { response ->
            val text = response.body.string()
            check(response.isSuccessful) { "连接失败 HTTP ${response.code}：${text.safeTake(240)}" }
        }
    }

    private fun testOpenAi(client: OkHttpClient, baseUrl: String, model: String, apiKey: String?, extraHeaders: Map<String, String>) {
        val body = """{"model":"${model.replace("\\", "\\\\").replace("\"", "\\\"")}","messages":[{"role":"user","content":"Reply with OK"}],"max_tokens":8}"""
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/chat/completions")
            .header("Content-Type", "application/json")
            .apply {
                extraHeaders.forEach { (k, v) -> header(k, v) }
                if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer $apiKey")
            }
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request.withOpenCodeSessionHeaders()).execute().use { response ->
            val text = response.body.string()
            check(response.isSuccessful) { "连接失败 HTTP ${response.code}：${text.safeTake(240)}" }
        }
    }

    /** 按"使用 Responses API"开关测试 /responses 端点（与运行时使用同一协议结构）。 */
    private fun testResponses(client: OkHttpClient, baseUrl: String, model: String, apiKey: String?, extraHeaders: Map<String, String>) {
        val escapedModel = model.replace("\\", "\\\\").replace("\"", "\\\"")
        val storeField = if (baseUrl.contains("chatgpt.com/backend-api/codex", ignoreCase = true)) "\"store\":false," else ""
        val body = """{"model":"$escapedModel",$storeField"input":[{"role":"user","content":[{"type":"input_text","text":"Reply with OK"}]}],"max_output_tokens":8}"""
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/responses")
            .header("Content-Type", "application/json")
            .apply {
                extraHeaders.forEach { (k, v) -> header(k, v) }
                if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer $apiKey")
            }
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request.withOpenCodeSessionHeaders()).execute().use { response ->
            val text = response.body.string()
            check(response.isSuccessful) { "连接失败 HTTP ${response.code}：${text.safeTake(240)}" }
        }
    }

    private fun testAnthropic(client: OkHttpClient, baseUrl: String, model: String, apiKey: String?, extraHeaders: Map<String, String>) {
        val body = """{"model":"${model.replace("\\", "\\\\").replace("\"", "\\\"")}","max_tokens":16,"messages":[{"role":"user","content":"Reply with OK"}]}"""
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/messages")
            .header("Content-Type", "application/json")
            .header("anthropic-version", "2023-06-01")
            .apply {
                extraHeaders.forEach { (k, v) -> header(k, v) }
                if (!apiKey.isNullOrBlank()) header("x-api-key", apiKey)
            }
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request.withOpenCodeSessionHeaders()).execute().use { response ->
            val text = response.body.string()
            check(response.isSuccessful) { "连接失败 HTTP ${response.code}：${text.safeTake(240)}" }
        }
    }

    private fun testGemini(client: OkHttpClient, baseUrl: String, model: String, apiKey: String?, extraHeaders: Map<String, String>) {
        val normalized = model.trim().removePrefix("models/")
        val body = """{"contents":[{"role":"user","parts":[{"text":"Reply with OK"}]}],"generationConfig":{"maxOutputTokens":8}}"""
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/models/$normalized:generateContent")
            .header("Content-Type", "application/json")
            .apply {
                extraHeaders.forEach { (k, v) -> header(k, v) }
                if (!apiKey.isNullOrBlank()) header("x-goog-api-key", apiKey)
            }
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request.withOpenCodeSessionHeaders()).execute().use { response ->
            val text = response.body.string()
            check(response.isSuccessful) { "连接失败 HTTP ${response.code}：${text.safeTake(240)}" }
        }
    }
}
