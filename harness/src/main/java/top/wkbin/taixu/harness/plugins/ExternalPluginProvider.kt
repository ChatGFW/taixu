package top.wkbin.taixu.harness.plugins

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import top.wkbin.taixu.harness.*
import top.wkbin.taixu.harness.bot.TaskBudgetGuard
import top.wkbin.taixu.harness.core.LlmApi

/** Buffered adapter over an external MCP tool. Only the selected model's transcript is shared. */
internal class ExternalPluginProvider(
    override val api: LlmApi,
    private val budgetGuard: TaskBudgetGuard? = null,
    private val invoke: suspend (JsonObject) -> PluginToolOutput,
) : LlmApiAdapter {
    constructor(api: LlmApi, invoke: suspend (JsonObject) -> PluginToolOutput) : this(api, null, invoke)

    override suspend fun chat(model: ModelConfig, messages: List<ApiMessage>): ChatResult {
        val inheritedClient = currentCoroutineContext()[BudgetedHttpClientContext]?.client
        if (budgetGuard != null && inheritedClient == null) {
            return budgetGuard.run(null, model, OkHttpClient()) { capped, managed ->
                withContext(BudgetedHttpClientContext(managed)) { chat(capped, messages) }
            }
        }
        // External providers configure their own credentials; the host key store is never forwarded.
        require(model.apiKey.isNullOrBlank() && model.apiKeys.all { it.isBlank() }) {
            "外部 Provider 请在插件内配置凭据，不接受宿主模型密钥"
        }
        val arguments = buildJsonObject {
            put("model", model.model)
            put("messages", Json.encodeToJsonElement(messages.map { it.copy(anthropicThinking = null, responsesTurn = null) }))
            put("maxTokens", model.maxTokens?.let(::JsonPrimitive) ?: JsonNull)
            put("temperature", model.temperature?.let(::JsonPrimitive) ?: JsonNull)
            put("tools", buildJsonArray {
                if (!model.pureChatMode && model.capabilities.nativeTools) {
                    ProviderClient.buildDynamicTools(model).forEach { definition ->
                        add(
                            buildJsonObject {
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", definition.function.name)
                                    put("description", definition.function.description)
                                    put("parameters", definition.function.parameters)
                                })
                            },
                        )
                    }
                }
            })
        }
        val requestBytes = arguments.toString().toByteArray(Charsets.UTF_8).size
        require(requestBytes <= 240 * 1024) { "外部 Provider 请求过大" }
        val activeBudget = TaskBudgetGuard.activeScope(inheritedClient)
        val reservationId = activeBudget?.reservePayload(requestBytes.toLong(), model.maxTokens?.toLong()?.takeIf { it > 0 })
        val output = invoke(arguments)
        check(output.success) { "外部 Provider 调用失败" }
        if (reservationId != null) activeBudget.markSucceeded(reservationId)
        require(output.text.toByteArray(Charsets.UTF_8).size <= 262_144) { "外部 Provider 返回过大" }
        val result = Json.parseToJsonElement(output.text).jsonObject
        require(result.keys.all { it in setOf("content", "reasoning", "toolCalls", "usage") }) { "Provider 结果含未知字段" }
        fun text(key: String): String? = result[key]?.let {
            if (it == JsonNull) null else (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
                ?: error("Provider 文字结果无效")
        }
        require(result["toolCalls"] == null || result["toolCalls"] is JsonArray) { "Provider 工具调用结果无效" }
        val tools = (result["toolCalls"] as? JsonArray).orEmpty().map { element ->
            val call = element.jsonObject
            require(call.keys == setOf("id", "name", "arguments") && call["arguments"] is JsonObject)
            require(listOf("id", "name").all { key -> (call[key] as? JsonPrimitive)?.let { it.isString && it.content.length in 1..128 } == true })
            ApiToolCallSpec(call.getValue("id").jsonPrimitive.content, call.getValue("name").jsonPrimitive.content,
                call.getValue("arguments").toString())
        }
        require(tools.size <= 32 && tools.map { it.id }.distinct().size == tools.size)
        val usage = parseUsage(result["usage"])
        return ChatResult(text("content"), tools, text("reasoning"), usage = usage)
    }

    override suspend fun chatStream(model: ModelConfig, messages: List<ApiMessage>, onReasoning: (String) -> Unit,
        onToolProgress: (ToolCallStreamProgress) -> Unit, onDelta: (String) -> Unit): ChatResult =
        chat(model, messages).also { result ->
            result.reasoningContent?.let(onReasoning)
            result.content?.let(onDelta)
        }

    private fun parseUsage(element: JsonElement?): ChatUsage {
        if (element == null || element == JsonNull) return ChatUsage()
        val obj = element as? JsonObject ?: throw IllegalArgumentException("Provider 用量结果无效")
        require(obj.keys.all { it in setOf("inputTokens", "outputTokens") }) { "Provider 用量含未知字段" }
        fun nonNegLong(key: String): Long = obj[key]?.takeIf { it != JsonNull }?.let { raw ->
            val prim = raw as? JsonPrimitive ?: throw IllegalArgumentException("Provider 用量字段无效")
            require(!prim.isString) { "Provider 用量字段须为整数" }
            val value = prim.longOrNull ?: throw IllegalArgumentException("Provider 用量字段无效")
            require(value >= 0L) { "Provider 用量不能为负" }
            value
        } ?: 0L
        return ChatUsage(inputTokens = nonNegLong("inputTokens"), outputTokens = nonNegLong("outputTokens"))
    }
}
