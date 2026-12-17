package top.wkbin.taixu.harness

import java.net.URI

/**
 * 协议自动推断（统一入口）：
 * - Anthropic 官方域名或厂商名含 anthropic/claude -> [ApiProtocol.ANTHROPIC]；
 * - Google AI Studio 官方域名且路径不含 `/openai`（`/v1beta` 原生端点），
 *   或厂商名/标识明确为 `gemini_native` / Google AI Studio / Gemini 原生 -> [ApiProtocol.GEMINI]；
 * - 其余（含 `.../v1beta/openai` 兼容端点）保持 [ApiProtocol.OPENAI] 向后兼容。
 */
internal object ProtocolInference {
    fun inferApiProtocol(baseUrl: String, provider: String): ApiProtocol {
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val path = uri?.path?.lowercase().orEmpty()
        val providerLower = provider.lowercase()
        return when {
            host == "api.anthropic.com" ||
                providerLower.contains("anthropic") ||
                providerLower.contains("claude") -> ApiProtocol.ANTHROPIC
            (host == "generativelanguage.googleapis.com" && !path.contains("/openai")) ||
                providerLower.contains("gemini_native") ||
                providerLower.contains("google ai studio") ||
                providerLower.contains("gemini 原生") -> ApiProtocol.GEMINI
            else -> ApiProtocol.OPENAI
        }
    }
}
