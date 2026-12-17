package top.wkbin.taixu.harness.oauth

import java.net.URI
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 支持浏览器订阅 OAuth 登录的模型服务商定义。 */
enum class SubscriptionOAuthProvider(
    val providerId: String,
    val catalogName: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val modelsUrl: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val clientId: String,
    val scopes: List<String>,
    val allowedApiHosts: Set<String>,
    val allowedApiPathPrefix: String,
) {
    OPENAI_CODEX(
        providerId = "openai_codex",
        catalogName = "OpenAI Codex (ChatGPT 订阅 OAuth)",
        displayName = "OpenAI Codex (ChatGPT)",
        defaultBaseUrl = "https://chatgpt.com/backend-api/codex",
        modelsUrl = "https://chatgpt.com/backend-api/codex/models",
        authorizationEndpoint = "https://auth.openai.com/oauth/authorize",
        tokenEndpoint = "https://auth.openai.com/oauth/token",
        clientId = "app_EMoamEEZ73f0CkXaXp7hrann",
        scopes = listOf("openid", "profile", "email", "offline_access"),
        allowedApiHosts = setOf("chatgpt.com"),
        allowedApiPathPrefix = "/backend-api/codex",
    ),
    XAI_GROK(
        providerId = "xai_grok_oauth",
        catalogName = "xAI Grok (订阅 OAuth)",
        displayName = "xAI Grok",
        defaultBaseUrl = "https://cli-chat-proxy.grok.com/v1",
        modelsUrl = "https://cli-chat-proxy.grok.com/v1/models",
        authorizationEndpoint = "https://auth.x.ai/oauth2/device/code",
        tokenEndpoint = "https://auth.x.ai/oauth2/token",
        clientId = "b1a00492-073a-47ea-816f-4c329264a828",
        scopes = listOf("openid", "profile", "email", "offline_access", "grok-cli:access", "api:access"),
        allowedApiHosts = setOf("cli-chat-proxy.grok.com"),
        allowedApiPathPrefix = "/v1",
    ),
    ;

    companion object {
        fun fromProviderId(id: String): SubscriptionOAuthProvider? =
            entries.firstOrNull { it.providerId.equals(id.trim(), ignoreCase = true) }

        fun resolve(provider: String, baseUrl: String): SubscriptionOAuthProvider? {
            val trimmedProvider = provider.trim()
            entries.firstOrNull {
                it.providerId.equals(trimmedProvider, ignoreCase = true) ||
                    it.catalogName.equals(trimmedProvider, ignoreCase = true) ||
                    it.displayName.equals(trimmedProvider, ignoreCase = true)
            }?.let { return it }

            val host = runCatching { URI(baseUrl.trim()).host?.lowercase() }.getOrNull().orEmpty()
            return entries.firstOrNull { host in it.allowedApiHosts }
        }
    }
}

@Serializable
data class ProviderOAuthCredential(
    val providerId: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val accountId: String? = null,
    val email: String? = null,
    val displayName: String? = null,
    val scopes: Set<String> = emptySet(),
    val expiresAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    override fun toString(): String = "ProviderOAuthCredential(providerId=$providerId, account=$email, redacted)"
}

data class ProviderOAuthAccountSummary(
    val provider: SubscriptionOAuthProvider,
    val signedIn: Boolean,
    val email: String? = null,
    val displayName: String? = null,
    val accountId: String? = null,
    val needsReauth: Boolean = false,
)

sealed interface ProviderOAuthLoginState {
    data object Idle : ProviderOAuthLoginState
    data class Authorizing(
        val provider: SubscriptionOAuthProvider,
        val authorizationUrl: String,
        val userCode: String? = null,
    ) : ProviderOAuthLoginState
    data class Failed(val provider: SubscriptionOAuthProvider, val message: String) : ProviderOAuthLoginState
}

internal data class ExtractedJwtClaims(
    val subject: String? = null,
    val email: String? = null,
    val name: String? = null,
    val chatgptAccountId: String? = null,
)

internal fun extractJwtClaims(jwt: String, json: Json = Json { ignoreUnknownKeys = true }): ExtractedJwtClaims? {
    val parts = jwt.trim().split('.')
    if (parts.size < 2) return null
    val payloadJson = runCatching {
        val decoded = Base64.getUrlDecoder().decode(parts[1])
        json.parseToJsonElement(String(decoded, Charsets.UTF_8)).jsonObject
    }.getOrNull() ?: return null
    val authClaim = payloadJson["https://api.openai.com/auth"] as? JsonObject
    val accountId = (authClaim?.get("chatgpt_account_id") as? JsonPrimitive)?.contentOrNull
        ?.takeIf { it.isNotBlank() && it.length <= 512 }
    return ExtractedJwtClaims(
        subject = (payloadJson["sub"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
        email = (payloadJson["email"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
        name = (payloadJson["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
        chatgptAccountId = accountId,
    )
}
