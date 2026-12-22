package top.wkbin.taixu.harness

/**
 * 跨厂商思考内容与私有签名块隔离器（对照 Mika `stripForeignPrivate` 适配）。
 *
 * 在模型组故障转移或用户会话中切换模型时，不同服务商/协议生成的
 * `reasoning_content`、`anthropicThinking`、`responsesTurn`、`google.thought_signature`
 * 不能原样发送给异源模型，否则上游常因签名不匹配或未知字段直接 HTTP 400。
 */
internal object ForeignPrivateBlockSanitizer {
    /**
     * 判断历史助手消息的生成来源是否与 [targetModel] 兼容（同 provider 且同协议）。
     * 历史消息缺少来源元信息时（旧记录），保守按不兼容处理，仅剥离不安全的私有协议块；
     * 若目标是 OpenAI 兼容协议且为普通 reasoning_content，仅在同来源或无来源冲突时保留。
     */
    fun isSameOrigin(
        sourceProvider: String?,
        sourceModel: String?,
        targetModel: ModelConfig,
    ): Boolean {
        val srcProvider = sourceProvider?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (!srcProvider.equals(targetModel.provider.trim(), ignoreCase = true)) return false
        val srcModel = sourceModel?.trim()?.takeIf { it.isNotEmpty() }
        if (srcModel != null && targetModel.protocol == ApiProtocol.OPENAI &&
            !srcModel.equals(targetModel.model.trim(), ignoreCase = true)
        ) {
            return true
        }
        return true
    }

    /** 目标模型是否支持 Google `thought_signature` 往返语义（原生 Gemini 或 Google OpenAI 兼容端点）。 */
    fun supportsGoogleToolSignatures(targetModel: ModelConfig): Boolean =
        targetModel.protocol == ApiProtocol.GEMINI ||
            (targetModel.protocol == ApiProtocol.OPENAI &&
                OpenAiEndpointCompat.detect(targetModel.baseUrl, targetModel.provider, targetModel.model).googleToolSignatures)

    /** 清洗单条投影后的 assistant [ApiMessage]，按 [targetModel] 剥离所有异源私有块。 */
    fun sanitizeAssistantMessage(
        message: ApiMessage,
        sourceProvider: String?,
        sourceModel: String?,
        targetModel: ModelConfig?,
    ): ApiMessage {
        if (targetModel == null || message.role != "assistant") return message
        val srcProvider = sourceProvider?.trim()?.takeIf { it.isNotEmpty() }
        val sameProvider = srcProvider != null && srcProvider.equals(targetModel.provider.trim(), ignoreCase = true)
        val explicitForeignProvider = srcProvider != null && !sameProvider
        val keptThinking = message.anthropicThinking?.takeIf {
            targetModel.protocol == ApiProtocol.ANTHROPIC && it.matches(targetModel)
        }
        val keptResponsesTurn = message.responsesTurn?.takeIf {
            targetModel.responseApiEnabled && it.matches(targetModel)
        }
        // 普通文本 reasoning_content：旧历史记录缺少 providerId 时保守保留（兼容 DeepSeek 思考模式）；
        // 仅当来源 provider 显式存在且与目标不同（跨厂商切换/转移）或目标为 Gemini 时剥离。
        val keptReasoning = if (!explicitForeignProvider && targetModel.protocol != ApiProtocol.GEMINI) {
            message.reasoning_content
        } else {
            null
        }
        val keepGoogleSig = supportsGoogleToolSignatures(targetModel) && !explicitForeignProvider
        val keptToolCalls = message.tool_calls?.map { call ->
            if (keepGoogleSig) {
                call
            } else if (call.extra_content != null) {
                call.copy(extra_content = null)
            } else {
                call
            }
        }
        if (keptThinking === message.anthropicThinking &&
            keptResponsesTurn === message.responsesTurn &&
            keptReasoning == message.reasoning_content &&
            keptToolCalls == message.tool_calls
        ) {
            return message
        }
        return message.copy(
            reasoning_content = keptReasoning,
            responsesTurn = keptResponsesTurn,
            anthropicThinking = keptThinking,
            tool_calls = keptToolCalls,
        )
    }

    /** 对整份待发送 [ApiMessage] 列表执行幂等剥离（例如跳过 `ApiMessageProjector` 的历史消息直投路径）。 */
    fun stripForeignForTarget(messages: List<ApiMessage>, targetModel: ModelConfig): List<ApiMessage> =
        messages.map { message ->
            if (message.role != "assistant") return@map message
            val keptThinking = message.anthropicThinking?.takeIf {
                targetModel.protocol == ApiProtocol.ANTHROPIC && it.matches(targetModel)
            }
            val keptResponses = message.responsesTurn?.takeIf {
                targetModel.responseApiEnabled && it.matches(targetModel)
            }
            val keepGoogleSig = supportsGoogleToolSignatures(targetModel)
            val keptToolCalls = message.tool_calls?.map { call ->
                if (keepGoogleSig || call.extra_content == null) call
                else call.copy(extra_content = null)
            }
            if (keptThinking === message.anthropicThinking &&
                keptResponses === message.responsesTurn &&
                keptToolCalls == message.tool_calls
            ) {
                message
            } else {
                message.copy(
                    anthropicThinking = keptThinking,
                    responsesTurn = keptResponses,
                    tool_calls = keptToolCalls,
                )
            }
        }
}
