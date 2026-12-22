package top.wkbin.taixu.harness

/**
 * Anthropic 思考签名 400 自愈回退（对照 Mika `AnthropicModel.dropStaleThinking` 适配）。
 *
 * 当 Claude 在前缀发生变化（历史压缩、工具展开、消息结构调整等）后校验失败并拒绝回传的
 * `thinking` / `redacted_thinking` 块签名时，返回 HTTP 400（典型文案含
 * `bound to a different conversation` / `cannot be modified` / `must start with a thinking block`）。
 * 命中后剥离本次请求历史中的所有 `anthropicThinking` 块并无增量重发一次；
 * 若本身未携带任何 `anthropicThinking` 块，则绝不重试，原样抛错。
 */
internal object AnthropicThinkingRecovery {
    private val STALE_THINKING_PATTERNS = listOf(
        "bound to a different conversation",
        "thinking blocks cannot be modified",
        "must start with a thinking block",
        "expected `thinking` or `redacted_thinking`",
        "expected thinking or redacted_thinking",
    )

    /** 判定 HTTP 400 错误正文是否属于可恢复的历史思考块签名失配。 */
    fun isStaleThinkingError(httpCode: Int, errorBody: String): Boolean {
        if (httpCode != 400 || errorBody.isBlank()) return false
        val lower = errorBody.lowercase()
        if (STALE_THINKING_PATTERNS.any { it in lower }) return true
        // 避免误判"signature 本身损坏"（需同时提到 thinking 与 invalid signature 才视作陈旧签名失配）
        return "thinking" in lower && "signature" in lower && "conversation" in lower
    }

    /** 检查消息列表中是否实际存在会被回传的历史 thinking 块。 */
    fun hasThinkingBlocks(messages: List<ApiMessage>, model: ModelConfig): Boolean =
        messages.any { it.role == "assistant" && it.anthropicThinking?.matches(model) == true }

    /** 返回剥离所有 `anthropicThinking` 块的新消息列表（保留可见正文、工具调用与原始对话记录）。 */
    fun stripThinkingBlocks(messages: List<ApiMessage>): List<ApiMessage> =
        messages.map { message ->
            if (message.anthropicThinking != null) message.copy(anthropicThinking = null) else message
        }

    /**
     * 执行带一次性思考签名自愈的请求：仅在携带了 thinking 块且遭遇 400 陈旧签名错误时，
     * 剥离 thinking 块后重发一次。
     */
    suspend fun <T> executeWithRecovery(
        messages: List<ApiMessage>,
        model: ModelConfig,
        canRetry: () -> Boolean = { true },
        call: suspend (List<ApiMessage>, ModelConfig) -> T,
    ): T = try {
        call(messages, model)
    } catch (error: StaleThinkingSignatureException) {
        if (!canRetry() || !hasThinkingBlocks(messages, model)) throw error.original
        try {
            call(stripThinkingBlocks(messages), model.copy(reasoningMode = ReasoningMode.DISABLED))
        } catch (second: StaleThinkingSignatureException) {
            throw second.original
        }
    }

    internal class StaleThinkingSignatureException(val original: Exception) : Exception(original.message, original)
}
