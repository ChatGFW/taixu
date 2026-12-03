package top.wkbin.taixu.harness

import kotlinx.serialization.json.*

internal fun parseAnthropicResponse(json: Json, model: ModelConfig, body: String): ChatResult {
    if (!ProviderClient.looksLikeJsonResponse(body)) {
        throw IllegalStateException(ProviderClient.formatHttpErrorMessage(200, body))
    }
    val root = json.parseToJsonElement(body).jsonObject
    val contentBlocks = root["content"]?.jsonArray.orEmpty()
    val text = StringBuilder()
    val reasoning = StringBuilder()
    val calls = mutableListOf<ApiToolCallSpec>()
    contentBlocks.forEach { block ->
        val obj = block as? JsonObject ?: return@forEach
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "text" -> text.append(obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "thinking" -> reasoning.append(obj["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "tool_use" -> calls += ApiToolCallSpec(
                id = obj["id"]?.jsonPrimitive?.contentOrNull?.ifBlank { ToolCallIdNormalizer.normalize(null) }
                    ?: ToolCallIdNormalizer.normalize(null),
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                argumentsJson = obj["input"]?.toString() ?: "{}",
            )
        }
    }
    return ChatResult(
        content = text.toString().ifEmpty { null },
        toolCalls = calls, anthropicThinking = AnthropicThinking.capture(model, contentBlocks.filterIsInstance<JsonObject>().filter {
            it["type"]?.jsonPrimitive?.content in setOf("thinking", "redacted_thinking")
        }),
        reasoningContent = reasoning.toString().ifEmpty { null },
        usage = (root["usage"] as? JsonObject)?.let(::parseUsage) ?: ChatUsage(),
    )
}

/** Anthropic usage：input/output_tokens + cache_read/cache_creation_input_tokens。 */
private fun parseUsage(usage: JsonObject): ChatUsage = ChatUsage(
    inputTokens = usage["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
    outputTokens = usage["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
    cacheReadTokens = usage["cache_read_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
    cacheWriteTokens = usage["cache_creation_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
)
