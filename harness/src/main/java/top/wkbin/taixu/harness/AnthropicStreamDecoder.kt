package top.wkbin.taixu.harness

import kotlinx.serialization.json.*
import top.wkbin.taixu.harness.effects.safePrefixEnd

internal class AnthropicStreamDecoder(
    private val json: Json,
    private val inputTokens: Int,
    private val onReasoning: (String) -> Unit,
    private val onToolProgress: (ToolCallStreamProgress) -> Unit,
    private val onDelta: (String) -> Unit,
    private val budget: StreamBudget,
) : ProviderStreamDecoder {
    val thinkingStream = AnthropicThinkingStream()
    private val text = StringBuilder()
    private val reasoningText = StringBuilder()
    // index -> 工具调用累积器（Claude 以 content block index 标识每个 tool_use）
    private val toolCalls = mutableMapOf<Int, ToolCallAccumulator>()
    private var usage = ChatUsage()
    var stopReason: String? = null
        private set
    var initialRejection: String? = null
        private set
    private var beforeMessage = true
    private var completed = false
    private var result: ChatResult? = null

    override fun accept(data: String): ProviderDecodeStatus {
        check(result == null) { "Stream already finalized" }
        val event = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull()
            ?: return ProviderDecodeStatus(false)
        if (event["type"] == null && event["error"] is JsonObject) {
            beforeMessage = false
            throw providerStreamError(event.toString())
        }
        val eventType = event["type"]?.jsonPrimitive?.contentOrNull
        if (beforeMessage) {
            if (eventType == "ping" && event.keys == setOf("type")) {
                return ProviderDecodeStatus(true)
            }
            beforeMessage = false
            if (eventType == "error") {
                val kind = extractStrictInitialRejection(event)
                if (kind != null) initialRejection = kind
                throw providerStreamError(event.toString(), allowImmediateKeyRotation = kind == "rate_limit_error")
            }
        }
        when (eventType) {
            "message_start" -> {
                val messageUsage = (event["message"] as? JsonObject)?.get("usage") as? JsonObject
                if (messageUsage != null) usage = parseUsage(messageUsage)
            }
            "message_delta" -> {
                val messageUsage = event["usage"] as? JsonObject
                if (messageUsage != null) {
                    val inputTokens = messageUsage["input_tokens"]?.jsonPrimitive?.longOrNull
                    val outputTokens = messageUsage["output_tokens"]?.jsonPrimitive?.longOrNull
                    val cacheReadTokens = messageUsage["cache_read_input_tokens"]?.jsonPrimitive?.longOrNull
                    val cacheWriteTokens = messageUsage["cache_creation_input_tokens"]?.jsonPrimitive?.longOrNull
                    usage = usage.copy(
                        inputTokens = inputTokens ?: usage.inputTokens,
                        outputTokens = outputTokens ?: usage.outputTokens,
                        cacheReadTokens = cacheReadTokens ?: usage.cacheReadTokens,
                        cacheWriteTokens = cacheWriteTokens ?: usage.cacheWriteTokens,
                    )
                }
                // pause_turn：服务端长思考/服务端工具暂停，客户端需原样回放续跑
                (event["delta"] as? JsonObject)?.get("stop_reason")
                    ?.jsonPrimitive?.contentOrNull?.let { stopReason = it }
            }
            "content_block_start" -> {
                val index = event["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                val block = event["content_block"] as? JsonObject
                if (block != null) thinkingStream.start(index, block, budget)
                if (block != null && block["type"]?.jsonPrimitive?.contentOrNull == "tool_use") {
                    toolCalls.getOrPut(index) { ToolCallAccumulator() }.apply {
                        id = block["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        name = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        publishProgress(onToolProgress)
                    }
                }
            }
            "content_block_delta" -> {
                val index = event["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                val delta = event["delta"] as? JsonObject ?: return ProviderDecodeStatus(true)
                when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                    "text_delta" -> delta["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { chunk ->
                        budget.add(chunk)
                        text.append(chunk)
                        onDelta(chunk)
                    }
                    "thinking_delta" -> delta["thinking"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { chunk ->
                        budget.add(chunk)
                        thinkingStream.appendThinking(index, chunk)
                        if (reasoningText.length < ProviderClient.MAX_STREAM_REASONING_CHARS) {
                            val remaining = ProviderClient.MAX_STREAM_REASONING_CHARS - reasoningText.length
                            reasoningText.append(chunk.substring(0, safePrefixEnd(chunk, remaining)))
                        }
                        onReasoning(chunk)
                    }
                    "signature_delta" -> delta["signature"]?.jsonPrimitive?.contentOrNull?.let { chunk ->
                        budget.add(chunk)
                        thinkingStream.appendSignature(index, chunk)
                    }
                    "input_json_delta" -> delta["partial_json"]?.jsonPrimitive?.contentOrNull?.let { chunk ->
                        toolCalls.getOrPut(index) { ToolCallAccumulator() }.apply {
                            arguments.append(chunk).also { budget.add(chunk) }
                            publishProgress(onToolProgress)
                        }
                    }
                }
            }
            "message_stop" -> {
                completed = true
                return ProviderDecodeStatus(true, true)
            }
            "error" -> throw providerStreamError(event.toString())
            else -> Unit
        }

        return ProviderDecodeStatus(true)
    }

    override fun finish(): ChatResult {
        result?.let { return it }
        requireStreamCompletion(completed, "Anthropic")
        requireOutputCompletion(stopReason, inputTokens, text.length + reasoningText.length)
        toolCalls.values.forEach { it.publishProgress(onToolProgress, force = true) }
        return ChatResult(
            content = text.toString().ifEmpty { null },
            // 无参数的工具调用（input={}）不会下发 input_json_delta，累积结果为空串，须兜底为 "{}"
            toolCalls = toolCalls.values.map {
                ApiToolCallSpec(
                    it.id.ifBlank { ToolCallIdNormalizer.normalize(null) },
                    it.name,
                    it.arguments.toString().ifBlank { "{}" },
                )
            },
            reasoningContent = reasoningText.toString().ifEmpty { null },
            usage = usage,
        ).also { result = it }
    }

    private fun parseUsage(usage: JsonObject): ChatUsage = ChatUsage(
        inputTokens = usage["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
        outputTokens = usage["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
        cacheReadTokens = usage["cache_read_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
        cacheWriteTokens = usage["cache_creation_input_tokens"]?.jsonPrimitive?.longOrNull ?: 0,
    )

    private fun extractStrictInitialRejection(event: JsonObject): String? {
        if (!event.keys.all { it in setOf("type", "error", "request_id") }) return null
        val reqId = event["request_id"]
        if (reqId != null && (reqId !is JsonPrimitive || !reqId.isString)) return null
        val err = event["error"] as? JsonObject ?: return null
        if (!err.keys.all { it in setOf("type", "message", "details") }) return null
        val msg = err["message"] as? JsonPrimitive ?: return null
        if (!msg.isString) return null
        val details = err["details"]
        if (details != null) {
            val detailsObj = details as? JsonObject ?: return null
            val errorCode = detailsObj["error_code"] as? JsonPrimitive ?: return null
            if (detailsObj.size != 1 || !errorCode.isString) return null
        }
        val kind = (err["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        return kind.takeIf { it == "rate_limit_error" || it == "overloaded_error" }
    }
}
