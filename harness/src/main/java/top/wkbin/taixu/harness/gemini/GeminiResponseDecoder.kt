package top.wkbin.taixu.harness.gemini

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import top.wkbin.taixu.harness.ApiToolCallSpec
import top.wkbin.taixu.harness.ChatResult
import top.wkbin.taixu.harness.ChatUsage
import top.wkbin.taixu.harness.StreamBudget
import top.wkbin.taixu.harness.ToolCallStreamProgress
import top.wkbin.taixu.harness.providerStreamError
import top.wkbin.taixu.harness.requireOutputCompletion
import top.wkbin.taixu.harness.requireStreamCompletion

/** 解析 Google Gemini `generateContent` / `streamGenerateContent`（SSE）响应，支持 `thoughtSignature` 捕获与终止校验。 */
internal class GeminiResponseDecoder(
    private val json: Json,
    private val onReasoning: (String) -> Unit = {},
    private val onToolProgress: (ToolCallStreamProgress) -> Unit = {},
    private val onDelta: (String) -> Unit = {},
    private val budget: StreamBudget = StreamBudget(),
) {
    private val contentBuf = StringBuilder()
    private val reasoningBuf = StringBuilder()
    private val toolCalls = mutableListOf<ApiToolCallSpec>()
    private var latestUsage = ChatUsage()
    private var pendingThoughtSignature: String? = null
    private var finishReason: String? = null
    private var sawFinishReason = false
    private var blockReason: String? = null

    fun acceptChunk(rawJson: String): Boolean {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return false
        if ("error" in root) {
            throw providerStreamError(
                rawJson,
                allowImmediateKeyRotation = contentBuf.isEmpty() && reasoningBuf.isEmpty() && toolCalls.isEmpty(),
            )
        }
        var recognized = false

        val usageObj = root["usageMetadata"] as? JsonObject
        if (usageObj != null) {
            recognized = true
            latestUsage = parseUsage(usageObj)
        }
        val promptFeedback = root["promptFeedback"] as? JsonObject
        val fbBlock = promptFeedback?.let { partString(it, "blockReason") }?.takeIf { it.isNotBlank() }
        if (fbBlock != null) {
            recognized = true
            blockReason = fbBlock
        }

        val candidates = root["candidates"] as? JsonArray ?: return recognized
        val firstCandidate = candidates.firstOrNull() as? JsonObject ?: return recognized
        recognized = true
        partString(firstCandidate, "finishReason")?.takeIf { it.isNotBlank() }?.let { reason ->
            finishReason = reason
            sawFinishReason = true
        }
        val contentObj = firstCandidate["content"] as? JsonObject ?: return recognized
        val parts = contentObj["parts"] as? JsonArray ?: return recognized

        parts.forEach { el ->
            val part = el as? JsonObject ?: return@forEach
            val partSig = partString(part, "thoughtSignature") ?: partString(part, "thought_signature")
            val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
            val text = partString(part, "text")
            val fnCall = part["functionCall"] as? JsonObject

            if (isThought) {
                if (!partSig.isNullOrBlank()) pendingThoughtSignature = partSig
                if (!text.isNullOrEmpty()) {
                    budget.add(text)
                    reasoningBuf.append(text)
                    onReasoning(text)
                }
            } else if (fnCall != null) {
                val name = partString(fnCall, "name").orEmpty()
                val argsObj = fnCall["args"] as? JsonObject ?: JsonObject(emptyMap())
                val argsJson = argsObj.toString()
                budget.add(argsJson)
                val signature = partSig?.takeIf { it.isNotBlank() } ?: pendingThoughtSignature
                pendingThoughtSignature = null
                val callId = partString(fnCall, "id")?.takeIf { it.isNotBlank() } ?: "gemini_call_${toolCalls.size}"
                toolCalls += ApiToolCallSpec(
                    id = callId,
                    name = name,
                    argumentsJson = argsJson,
                    thoughtSignature = signature,
                )
                onToolProgress(ToolCallStreamProgress(name = name, addedLines = 0, deletedLines = 0, argumentChars = argsJson.length))
            } else {
                if (!partSig.isNullOrBlank()) pendingThoughtSignature = partSig
                if (!text.isNullOrEmpty()) {
                    budget.add(text)
                    contentBuf.append(text)
                    onDelta(text)
                }
            }
        }
        return recognized
    }

    fun finish(stream: Boolean): ChatResult {
        val blocked = blockReason
        if (!blocked.isNullOrBlank() && contentBuf.isEmpty() && toolCalls.isEmpty()) {
            throw IllegalStateException("Gemini 请求被安全策略拦截（blockReason=$blocked）")
        }
        if (stream) {
            requireStreamCompletion(sawFinishReason, "Gemini")
        }
        when (finishReason?.uppercase()) {
            "MAX_TOKENS" -> requireOutputCompletion("max_tokens", latestUsage.inputTokens.toInt(), contentBuf.length)
            "SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII" ->
                throw IllegalStateException("Gemini 触发安全或合规拦截（finishReason=$finishReason）")
            "MALFORMED_FUNCTION_CALL" ->
                throw IllegalStateException("Gemini 工具调用格式异常（finishReason=MALFORMED_FUNCTION_CALL）")
        }
        return buildResult()
    }

    fun buildResult(): ChatResult = ChatResult(
        content = contentBuf.toString().takeIf { it.isNotBlank() },
        toolCalls = toolCalls.toList(),
        reasoningContent = reasoningBuf.toString().takeIf { it.isNotBlank() },
        usage = latestUsage,
    )

    private fun parseUsage(obj: JsonObject): ChatUsage {
        val prompt = obj.long("promptTokenCount")
        val candidates = obj.long("candidatesTokenCount")
        val thoughts = obj.long("thoughtsTokenCount")
        val cached = obj.long("cachedContentTokenCount")
        return ChatUsage(
            inputTokens = prompt,
            outputTokens = candidates + thoughts,
            reasoningTokens = thoughts,
            cacheReadTokens = cached,
        )
    }

    private fun partString(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: 0L
}
