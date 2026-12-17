package top.wkbin.taixu.harness.oauth

import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import top.wkbin.taixu.harness.ProviderStreamIo
import top.wkbin.taixu.harness.mcp.oauth.OAuthEndpointPolicy
import top.wkbin.taixu.harness.mcp.oauth.OAuthPkce
import top.wkbin.taixu.harness.mcp.oauth.requireSecureEndpoint

internal data class ProviderOAuthPrompt(
    val provider: SubscriptionOAuthProvider,
    val authorizationUrl: String,
    val userCode: String? = null,
)

internal class ProviderOAuthTerminalException(message: String) : IllegalStateException(message)

internal data class ProviderOAuthEndpoints(
    val codexAuthorizeEndpoint: String = SubscriptionOAuthProvider.OPENAI_CODEX.authorizationEndpoint,
    val codexTokenEndpoint: String = SubscriptionOAuthProvider.OPENAI_CODEX.tokenEndpoint,
    val codexModelsUrl: String = SubscriptionOAuthProvider.OPENAI_CODEX.modelsUrl,
    val xaiDeviceCodeEndpoint: String = SubscriptionOAuthProvider.XAI_GROK.authorizationEndpoint,
    val xaiTokenEndpoint: String = SubscriptionOAuthProvider.XAI_GROK.tokenEndpoint,
    val xaiModelsUrl: String = SubscriptionOAuthProvider.XAI_GROK.modelsUrl,
    val allowedXaiVerificationHosts: Set<String> = DEFAULT_XAI_VERIFICATION_HOSTS,
) {
    companion object {
        val DEFAULT_XAI_VERIFICATION_HOSTS = setOf("auth.x.ai", "accounts.x.ai", "grok.com", "www.grok.com")
    }
}

/**
 * 订阅 OAuth 客户端（Codex PKCE + Grok Device-Code + 单飞 Refresh + 账号模型同步）。
 * HTTP 客户端显式禁用重定向，防止令牌请求或 Bearer 头被 3xx 跳转到第三方域。
 */
internal class ProviderOAuthClient(
    httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val endpoints: ProviderOAuthEndpoints = ProviderOAuthEndpoints(),
    private val callbackFactory: () -> LoopbackOAuthCallbackServer = { LoopbackOAuthCallbackServer() },
    private val pollDelay: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    private val client = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun loginCodex(onPrompt: (ProviderOAuthPrompt) -> Unit): ProviderOAuthCredential {
        val provider = SubscriptionOAuthProvider.OPENAI_CODEX
        val state = OAuthPkce.randomState()
        val nonce = OAuthPkce.randomState()
        val verifier = OAuthPkce.codeVerifier()
        val challenge = OAuthPkce.challenge(verifier)
        OAuthEndpointPolicy.requireSecureEndpoint(endpoints.codexAuthorizeEndpoint)
        OAuthEndpointPolicy.requireSecureEndpoint(endpoints.codexTokenEndpoint)

        val receiver = runCatching { callbackFactory() }.getOrElse {
            throw IllegalStateException("无法启动 Codex 本地登录回调（127.0.0.1:${LoopbackOAuthCallbackServer.CODEX_CALLBACK_PORT} 可能被占用）", it)
        }
        return receiver.use {
            val authorizeUrl = endpoints.codexAuthorizeEndpoint.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", provider.clientId)
                .addQueryParameter("response_type", "code")
                .addQueryParameter("redirect_uri", receiver.redirectUri)
                .addQueryParameter("scope", provider.scopes.joinToString(" "))
                .addQueryParameter("state", state)
                .addQueryParameter("nonce", nonce)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("code_challenge", challenge)
                .addQueryParameter("id_token_add_organizations", "true")
                .addQueryParameter("codex_cli_simplified_flow", "true")
                .addQueryParameter("originator", CODEX_ORIGINATOR)
                .build()
                .toString()

            onPrompt(ProviderOAuthPrompt(provider, authorizeUrl))
            val code = receiver.awaitAuthorizationCode(state)
            val responseJson = postForm(
                endpoints.codexTokenEndpoint,
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to provider.clientId,
                    "code" to code,
                    "code_verifier" to verifier,
                    "redirect_uri" to receiver.redirectUri,
                ),
            )
            buildCredential(provider, responseJson)
        }
    }

    suspend fun loginGrok(onPrompt: (ProviderOAuthPrompt) -> Unit): ProviderOAuthCredential {
        val provider = SubscriptionOAuthProvider.XAI_GROK
        OAuthEndpointPolicy.requireSecureEndpoint(endpoints.xaiDeviceCodeEndpoint)
        OAuthEndpointPolicy.requireSecureEndpoint(endpoints.xaiTokenEndpoint)
        val deviceJson = postForm(
            endpoints.xaiDeviceCodeEndpoint,
            mapOf(
                "client_id" to provider.clientId,
                "scope" to provider.scopes.joinToString(" "),
            ),
        )
        val deviceCode = requireJsonString(deviceJson, "device_code")
        val userCode = requireJsonString(deviceJson, "user_code").also { require(it.length <= 128) }
        val verificationUri = jsonString(deviceJson, "verification_uri_complete")
            ?.takeIf { it.isNotBlank() }
            ?: requireJsonString(deviceJson, "verification_uri")
        validateVerificationUri(verificationUri)

        val expiresIn = ((deviceJson["expires_in"] as? JsonPrimitive)?.longOrNull ?: 600L).coerceIn(30L, 3_600L)
        var intervalSec = ((deviceJson["interval"] as? JsonPrimitive)?.longOrNull ?: 5L).coerceIn(1L, 60L)
        val deadlineMs = System.currentTimeMillis() + expiresIn * 1_000L
        onPrompt(ProviderOAuthPrompt(provider, verificationUri, userCode))

        while (true) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0) throw IllegalStateException("Grok 设备授权码已过期，请重试")
            pollDelay(minOf(intervalSec * 1_000L, remainingMs))
            val result = postFormAllowError(
                endpoints.xaiTokenEndpoint,
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "client_id" to provider.clientId,
                    "device_code" to deviceCode,
                ),
            )
            if (result.isSuccess) {
                return buildCredential(provider, result.body)
            }
            val err = jsonString(result.body, "error").orEmpty()
            when (err) {
                "authorization_pending" -> Unit
                "slow_down" -> intervalSec = (intervalSec + 5L).coerceAtMost(60L)
                "expired_token" -> throw IllegalStateException("Grok 设备授权码已过期，请重新登录")
                "access_denied" -> throw IllegalStateException("用户拒绝了 Grok 登录授权")
                else -> throw IllegalStateException("Grok 登录失败：${jsonString(result.body, "error_description") ?: err.ifBlank { "HTTP ${result.code}" }}")
            }
        }
    }

    suspend fun refresh(provider: SubscriptionOAuthProvider, refreshToken: String): ProviderOAuthCredential {
        val tokenEndpoint = when (provider) {
            SubscriptionOAuthProvider.OPENAI_CODEX -> endpoints.codexTokenEndpoint
            SubscriptionOAuthProvider.XAI_GROK -> endpoints.xaiTokenEndpoint
        }
        OAuthEndpointPolicy.requireSecureEndpoint(tokenEndpoint)
        val result = postFormAllowError(
            tokenEndpoint,
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to provider.clientId,
                "refresh_token" to refreshToken,
            ),
        )
        if (!result.isSuccess) {
            val err = jsonString(result.body, "error")?.lowercase().orEmpty()
            if (err in TERMINAL_REFRESH_ERRORS || result.code == 401 || result.code == 403) {
                throw ProviderOAuthTerminalException("订阅凭据刷新被拒绝 ($err)，请重新登录")
            }
            throw IllegalStateException("刷新 OAuth 令牌失败 (HTTP ${result.code})")
        }
        return buildCredential(provider, result.body, fallbackRefresh = refreshToken)
    }

    suspend fun fetchAccountModels(provider: SubscriptionOAuthProvider, credential: ProviderOAuthCredential): List<String> =
        withContext(Dispatchers.IO) {
            val modelsUrl = when (provider) {
                SubscriptionOAuthProvider.OPENAI_CODEX -> endpoints.codexModelsUrl
                SubscriptionOAuthProvider.XAI_GROK -> endpoints.xaiModelsUrl
            }
            OAuthEndpointPolicy.requireSecureEndpoint(modelsUrl)
            val req = Request.Builder()
                .url(modelsUrl)
                .header("Authorization", "Bearer ${credential.accessToken}")
                .apply {
                    if (provider == SubscriptionOAuthProvider.OPENAI_CODEX) {
                        credential.accountId?.takeIf { it.isNotBlank() }?.let { header("ChatGPT-Account-Id", it) }
                    }
                }
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = ProviderStreamIo.readUtf8Bounded(resp.body.source(), MAX_OAUTH_BODY_BYTES).first
                check(resp.isSuccessful) { "获取订阅可用模型失败 HTTP ${resp.code}" }
                val root = json.parseToJsonElement(text).jsonObject
                val fromData = root["data"]?.jsonArray?.mapNotNull { (it as? JsonObject)?.let { o -> jsonString(o, "id") } }.orEmpty()
                val fromModels = root["models"]?.jsonArray?.mapNotNull { item ->
                    val o = item as? JsonObject ?: return@mapNotNull null
                    jsonString(o, "slug") ?: jsonString(o, "id") ?: jsonString(o, "name")
                }.orEmpty()
                (fromData + fromModels).distinct().sorted()
            }
        }

    private fun validateVerificationUri(rawUri: String) {
        val uri = runCatching { URI(rawUri) }.getOrNull()
            ?: throw IllegalStateException("Grok 返回了无效的验证地址")
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase().orEmpty()
        require(scheme == "https" && uri.rawUserInfo == null && host in endpoints.allowedXaiVerificationHosts) {
            "Grok 验证地址主机不被允许：$host"
        }
    }

    private data class FormResponse(val code: Int, val isSuccess: Boolean, val body: JsonObject)

    private suspend fun postForm(url: String, params: Map<String, String>): JsonObject {
        val res = postFormAllowError(url, params)
        check(res.isSuccess) {
            val detail = jsonString(res.body, "error_description") ?: jsonString(res.body, "error") ?: "HTTP ${res.code}"
            "OAuth 请求失败：$detail"
        }
        return res.body
    }

    private suspend fun postFormAllowError(url: String, params: Map<String, String>): FormResponse = withContext(Dispatchers.IO) {
        val form = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url(url).post(form).build()
        try {
            client.newCall(req).execute().use { resp ->
                val text = ProviderStreamIo.readUtf8Bounded(resp.body.source(), MAX_OAUTH_BODY_BYTES).first
                val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
                FormResponse(resp.code, resp.isSuccessful, obj)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    private fun buildCredential(
        provider: SubscriptionOAuthProvider,
        body: JsonObject,
        fallbackRefresh: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ProviderOAuthCredential {
        val accessToken = requireJsonString(body, "access_token")
        val refreshToken = jsonString(body, "refresh_token")?.takeIf { it.isNotBlank() } ?: fallbackRefresh
        val idToken = jsonString(body, "id_token")?.takeIf { it.isNotBlank() }
        val expiresIn = (body["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3_600L
        val accessClaims = extractJwtClaims(accessToken, json)
        val idClaims = idToken?.let { extractJwtClaims(it, json) }
        val accountId = accessClaims?.chatgptAccountId ?: idClaims?.chatgptAccountId
        if (provider == SubscriptionOAuthProvider.OPENAI_CODEX && accountId.isNullOrBlank()) {
            throw IllegalStateException("Codex 凭据缺少 chatgpt_account_id 声明，请重新登录")
        }
        val scopes = jsonString(body, "scope")?.split(' ', ',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        val email = accessClaims?.email ?: idClaims?.email
        val displayName = accessClaims?.name ?: idClaims?.name ?: email
        return ProviderOAuthCredential(
            providerId = provider.providerId,
            accessToken = accessToken,
            refreshToken = refreshToken,
            idToken = idToken,
            accountId = accountId ?: accessClaims?.subject ?: idClaims?.subject,
            email = email,
            displayName = displayName,
            scopes = scopes,
            expiresAtMs = nowMs + expiresIn.coerceAtLeast(1L) * 1_000L,
            updatedAtMs = nowMs,
        )
    }

    private fun requireJsonString(obj: JsonObject, key: String): String =
        jsonString(obj, key)?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("OAuth 响应缺少字段：$key")

    private fun jsonString(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val CODEX_ORIGINATOR = "taixu"
        const val MAX_OAUTH_BODY_BYTES = 512L * 1024L
        val TERMINAL_REFRESH_ERRORS = setOf(
            "invalid_grant",
            "invalid_refresh_token",
            "token_expired",
            "refresh_token_expired",
            "refresh_token_invalidated",
            "refresh_token_reused",
        )
    }
}
