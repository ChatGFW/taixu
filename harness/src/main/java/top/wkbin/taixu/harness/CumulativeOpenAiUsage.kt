package top.wkbin.taixu.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 物理 SSE 流维度的累计用量合并器（净室移植自 dsh-Go `cumulativeOpenAIUsage`）。
 *
 * 部分 OpenAI / Responses / 兼容网关会在早期事件下发 `prompt_tokens` / `cached_tokens`，
 * 在后续或终态帧只下发 `completion_tokens` / `reasoning_tokens` 等稀疏字段；
 * 直接整块替换会丢掉前序计数。此累加器按 `responseId` 隔离并在每条物理流内按字段覆写，
 * 仅更新本次显式出现的非 null 字段，保留未重复字段。
 */
internal class CumulativeOpenAiUsage {
    private var lastResponseId: String? = null
    private var currentUsage = ChatUsage()

    fun current(): ChatUsage = currentUsage

    fun observeChatCompletions(responseId: String?, block: JsonObject): ChatUsage {
        switchResponseIfNeeded(responseId)
        val prompt = block.longOrNull("prompt_tokens")
        val completion = block.longOrNull("completion_tokens")
        val completionDetails = block["completion_tokens_details"] as? JsonObject
        val reasoning = completionDetails?.longOrNull("reasoning_tokens")
        val promptDetails = block["prompt_tokens_details"] as? JsonObject
        val cacheRead = promptDetails?.longOrNull("cached_tokens")
            ?: block.longOrNull("prompt_cache_hit_tokens")
            ?: block.longOrNull("cached_tokens")
        val cacheWrite = block.longOrNull("prompt_cache_miss_tokens")

        currentUsage = currentUsage.copy(
            inputTokens = prompt ?: currentUsage.inputTokens,
            outputTokens = completion ?: currentUsage.outputTokens,
            reasoningTokens = reasoning ?: currentUsage.reasoningTokens,
            cacheReadTokens = cacheRead ?: currentUsage.cacheReadTokens,
            cacheWriteTokens = cacheWrite ?: currentUsage.cacheWriteTokens,
        )
        return currentUsage
    }

    fun observeResponses(responseId: String?, block: JsonObject): ChatUsage {
        switchResponseIfNeeded(responseId)
        val input = block.longOrNull("input_tokens")
        val output = block.longOrNull("output_tokens")
        val outDetails = block["output_tokens_details"] as? JsonObject
        val reasoning = outDetails?.longOrNull("reasoning_tokens")
        val inDetails = block["input_tokens_details"] as? JsonObject
        val cacheRead = inDetails?.longOrNull("cached_tokens")
        val cacheWrite = inDetails?.longOrNull("cache_write_tokens")

        currentUsage = currentUsage.copy(
            inputTokens = input ?: currentUsage.inputTokens,
            outputTokens = output ?: currentUsage.outputTokens,
            reasoningTokens = reasoning ?: currentUsage.reasoningTokens,
            cacheReadTokens = cacheRead ?: currentUsage.cacheReadTokens,
            cacheWriteTokens = cacheWrite ?: currentUsage.cacheWriteTokens,
        )
        return currentUsage
    }

    private fun switchResponseIfNeeded(responseId: String?) {
        val clean = responseId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (lastResponseId != null && lastResponseId != clean) {
            currentUsage = ChatUsage()
        }
        lastResponseId = clean
    }

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
}
