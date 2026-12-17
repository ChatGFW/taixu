package top.wkbin.taixu.harness

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun anthropicCacheControl(model: ModelConfig): JsonObject = buildJsonObject {
    put("type", "ephemeral")
    if (model.promptCacheTtl1h) put("ttl", "1h")
}

/**
 * 为 Anthropic Messages 注入用户侧前缀缓存断点：
 * 1. 末尾为 tool_result（含合并的视觉观察图片）时，把断点打在最后一个 tool_result 上，避开瞬态 image block；
 * 2. 倒数第二条真实用户消息，打在最后一个非 image 的 block 上，避免把断点落在仅存活一轮的图片观察上。
 */
internal fun applyAnthropicUserCacheBreakpoints(model: ModelConfig, messages: MutableList<JsonObject>) {
    if (!model.capabilities.promptCaching) return
    val realUserIndices = messages.indices.filter { index ->
        val message = messages[index]
        if (message["role"]?.jsonPrimitive?.contentOrNull != "user") return@filter false
        val blocks = message["content"]?.jsonArray ?: return@filter false
        blocks.none { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "tool_result" } &&
            blocks.any { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "text" }
    }
    val last = messages.lastOrNull()
    if (last?.get("role")?.jsonPrimitive?.contentOrNull == "user") {
        val lastBlocks = last["content"]?.jsonArray
        if (lastBlocks != null && lastBlocks.any { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "tool_result" }) {
            messages[messages.lastIndex] = injectCacheControlToLastStableBlock(
                message = last,
                cacheControl = anthropicCacheControl(model),
                preferToolResult = true,
            )
        }
    }
    if (realUserIndices.size < 2) return
    val targetIndex = realUserIndices[realUserIndices.size - 2]
    messages[targetIndex] = injectCacheControlToLastStableBlock(
        message = messages[targetIndex],
        cacheControl = anthropicCacheControl(model),
        preferToolResult = false,
    )
}

internal fun injectCacheControlToLastStableBlock(
    message: JsonObject,
    cacheControl: JsonObject,
    preferToolResult: Boolean,
): JsonObject {
    val content = message["content"]?.jsonArray ?: return message
    if (content.isEmpty()) return message
    val targetIdx = if (preferToolResult) {
        content.indexOfLast { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "tool_result" }
    } else {
        content.indexOfLast { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull != "image" }
    }
    if (targetIdx < 0) return message
    val cachedContent = JsonArray(
        content.mapIndexed { index, block ->
            if (index != targetIdx) {
                block
            } else {
                JsonObject(
                    block.jsonObject.toMutableMap().apply {
                        this["cache_control"] = cacheControl
                    },
                )
            }
        },
    )
    return JsonObject(message.toMutableMap().apply { this["content"] = cachedContent })
}
