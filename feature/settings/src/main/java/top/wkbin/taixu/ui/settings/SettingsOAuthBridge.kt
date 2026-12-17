package top.wkbin.taixu.ui.settings

import top.wkbin.taixu.harness.oauth.ProviderOAuthManager
import top.wkbin.taixu.harness.oauth.SubscriptionOAuthProvider

internal data class OAuthProbeAuth(
    val accessToken: String,
    val extraHeaders: Map<String, String>,
    val useResponsesApi: Boolean,
)

/**
 * Settings UI 与 [ProviderOAuthManager] 之间的轻量桥接：
 * - 识别 Codex / Grok 订阅 OAuth 服务商，防止设置页「发现模型 / 测试连接 / 三项探针」
 *   在 API Key 为空时误回落读取全局其他服务商的 API Key；
 * - 为连接测试与三项探针注入当前有效的 OAuth Bearer Token 与 `ChatGPT-Account-Id`。
 */
internal object SettingsOAuthBridge {

    fun resolveProvider(providerIdOrName: String?, baseUrl: String): SubscriptionOAuthProvider? =
        SubscriptionOAuthProvider.resolve(providerIdOrName.orEmpty(), baseUrl)

    suspend fun discoverModels(
        oauthManager: ProviderOAuthManager?,
        provider: SubscriptionOAuthProvider,
    ): List<String> {
        val manager = oauthManager ?: throw IllegalStateException("${provider.displayName} 订阅认证管理器未就绪")
        return manager.syncModels(provider)
    }

    suspend fun resolveProbeAuth(
        oauthManager: ProviderOAuthManager?,
        provider: SubscriptionOAuthProvider,
        baseUrl: String,
    ): OAuthProbeAuth {
        val manager = oauthManager ?: throw IllegalStateException("${provider.displayName} 订阅认证管理器未就绪")
        val authorized = manager.prepareAuthorizedModel(
            top.wkbin.taixu.harness.ModelConfig(
                name = provider.catalogName,
                provider = provider.providerId,
                model = "probe",
                baseUrl = baseUrl.ifBlank { provider.defaultBaseUrl },
                apiKey = null,
            ),
            forceRefresh = false,
        )
        val headers = authorized.customHeaders.lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx <= 0) null
                else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
            .toMap()
        return OAuthProbeAuth(
            accessToken = authorized.apiKey.orEmpty(),
            extraHeaders = headers,
            useResponsesApi = authorized.responseApiEnabled,
        )
    }
}
