package top.wkbin.taixu.harness

import java.net.URI

/**
 * OpenAI 兼容端点特性矩阵（净室移植自 dsh-Go `piai-google-openai-store` /
 * `piai-mistral-openai-store` / `piai-dashscope-system-role` / `piai-google-tool-signature`）。
 *
 * 用于准确判定特定官方兼容端点是否拒绝 `store`、禁止 `developer` 角色，
 * 以及是否需要保留 Google OpenAI 端点的 `thought_signature` 往返语义。
 */
data class OpenAiEndpointCapabilities(
    val supportsStore: Boolean,
    val supportsDeveloperRole: Boolean,
    val googleToolSignatures: Boolean,
    val supportsReasoningEffort: Boolean,
)

object OpenAiEndpointCompat {
    private val DASHSCOPE_COMPAT_HOSTS = setOf(
        "dashscope.aliyuncs.com",
        "dashscope-intl.aliyuncs.com",
        "cn-hongkong.dashscope.aliyuncs.com",
        "maas.qianwenaiapi.com",
        "cn-beijing.maas.qianwenaiapi.com",
    )
    private val DASHSCOPE_REGIONAL_MAAS = Regex("""^[^.]+\.[^.]+\.maas\.aliyuncs\.com$""")
    private val DASHSCOPE_CODING_HOSTS = setOf(
        "coding.dashscope.aliyuncs.com",
        "coding-intl.dashscope.aliyuncs.com",
    )
    private val NON_STANDARD_HOSTS = setOf(
        "api.cerebras.ai",
        "api.mistral.ai",
        "api.x.ai",
        "api.deepseek.com",
        "api.z.ai",
        "opencode.ai",
        "api.moonshot.cn",
        "api.moonshot.ai",
        "api.together.xyz",
        "integrate.api.nvidia.com",
    )

    fun isGoogleOpenAiEndpoint(baseUrl: String): Boolean {
        val uri = parseHttpsDefaultPort(baseUrl) ?: return false
        return uri.host == "generativelanguage.googleapis.com" &&
            (uri.path == "/v1beta/openai" || uri.path == "/v1beta/openai/")
    }

    fun isMistralNativeEndpoint(baseUrl: String): Boolean {
        val uri = parseHttpsDefaultPort(baseUrl) ?: return false
        return uri.host == "api.mistral.ai" &&
            (uri.path == "/v1" || uri.path == "/v1/")
    }

    fun isDashScopeOpenAiEndpoint(baseUrl: String): Boolean {
        val uri = parseHttpsDefaultPort(baseUrl) ?: return false
        val host = uri.host ?: return false
        val path = uri.path.orEmpty()
        val compatMatch = (host in DASHSCOPE_COMPAT_HOSTS || DASHSCOPE_REGIONAL_MAAS.matches(host)) &&
            (path == "/compatible-mode/v1" || path == "/compatible-mode/v1/")
        val codingMatch = host in DASHSCOPE_CODING_HOSTS && (path == "/v1" || path == "/v1/")
        return compatMatch || codingMatch
    }

    fun detect(
        baseUrl: String,
        provider: String = "",
        modelName: String = "",
    ): OpenAiEndpointCapabilities {
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val lowerProvider = provider.lowercase()
        val lowerModel = modelName.lowercase()

        val isGoogleOpenAi = isGoogleOpenAiEndpoint(baseUrl)
        val isMistralNative = isMistralNativeEndpoint(baseUrl)
        val isDashScopeOpenAi = isDashScopeOpenAiEndpoint(baseUrl)
        val isOpenRouter = host.contains("openrouter.ai") || lowerProvider == "openrouter"
        val isNonStandard = host in NON_STANDARD_HOSTS ||
            lowerProvider in setOf("cerebras", "xai", "mistral", "deepseek", "moonshot", "together", "nvidia", "zai")
        val isOpenRouterDeveloperModel = isOpenRouter &&
            (lowerModel.startsWith("openai/") || lowerModel.startsWith("anthropic/"))

        val supportsStore = !isNonStandard && !isGoogleOpenAi && !isMistralNative
        val supportsDeveloperRole = !isDashScopeOpenAi && (isOpenRouterDeveloperModel || (!isNonStandard && !isOpenRouter))
        val noReasoningEffort = host == "api.x.ai" || lowerProvider == "xai" ||
            host == "api.z.ai" || lowerProvider == "zai" ||
            host == "api.moonshot.cn" || host == "api.moonshot.ai" || lowerProvider == "moonshot" ||
            host == "api.together.xyz" || lowerProvider == "together" ||
            host == "gateway.ai.cloudflare.com" ||
            host == "integrate.api.nvidia.com" || lowerProvider == "nvidia"

        return OpenAiEndpointCapabilities(
            supportsStore = supportsStore,
            supportsDeveloperRole = supportsDeveloperRole,
            googleToolSignatures = isGoogleOpenAi,
            supportsReasoningEffort = !noReasoningEffort,
        )
    }

    fun systemMessageRole(
        baseUrl: String,
        provider: String = "",
        modelName: String = "",
        preferDeveloper: Boolean = false,
    ): String = if (preferDeveloper && detect(baseUrl, provider, modelName).supportsDeveloperRole) {
        "developer"
    } else {
        "system"
    }

    private fun parseHttpsDefaultPort(baseUrl: String): URI? {
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.port != -1) return null
        return URI(uri.scheme.lowercase(), null, uri.host?.lowercase() ?: return null, -1, uri.path, null, null)
    }
}
