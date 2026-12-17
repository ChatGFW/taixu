package top.wkbin.taixu.harness.oauth

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import top.wkbin.taixu.harness.ModelConfig

/**
 * 订阅 OAuth 运行期协调器：
 * - 单飞刷新：每个 Provider 一把 [Mutex] + 原子递增代次 [generations]，登出或重新登录时递增代次，
 *   正在途中的旧刷新返回时若代次已过期，绝不覆盖新凭据或复活已登出账号；
 * - 主机白名单硬守卫：仅允许把订阅 Bearer 令牌与 `ChatGPT-Account-Id` 发往各自官方域，
 *   防止用户或外部修改 `baseUrl` 将订阅凭据泄漏至第三方中转站。
 */
class ProviderOAuthManager internal constructor(
    private val storage: ProviderOAuthStorage,
    private val client: ProviderOAuthClient,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val mutexes = ConcurrentHashMap<SubscriptionOAuthProvider, Mutex>()
    private val generations = ConcurrentHashMap<SubscriptionOAuthProvider, AtomicLong>()
    private val inFlightRefreshes = ConcurrentHashMap<SubscriptionOAuthProvider, CompletableDeferred<ProviderOAuthCredential>>()
    private val _summaries = MutableStateFlow(buildSummaries(storage.loadAll()))
    val summaries: StateFlow<Map<SubscriptionOAuthProvider, ProviderOAuthAccountSummary>> = _summaries.asStateFlow()

    private val _loginState = MutableStateFlow<ProviderOAuthLoginState>(ProviderOAuthLoginState.Idle)
    val loginState: StateFlow<ProviderOAuthLoginState> = _loginState.asStateFlow()

    fun isSubscriptionProvider(model: ModelConfig): Boolean =
        SubscriptionOAuthProvider.resolve(model.provider, model.baseUrl) != null

    suspend fun login(
        provider: SubscriptionOAuthProvider,
        onAuthorizationReady: (url: String, userCode: String?) -> Unit,
    ): ProviderOAuthAccountSummary {
        val lock = mutexFor(provider)
        val gen = genFor(provider)
        val cred = try {
            val promptHandler: (ProviderOAuthPrompt) -> Unit = { prompt ->
                _loginState.value = ProviderOAuthLoginState.Authorizing(
                    provider = provider,
                    authorizationUrl = prompt.authorizationUrl,
                    userCode = prompt.userCode,
                )
                onAuthorizationReady(prompt.authorizationUrl, prompt.userCode)
            }
            when (provider) {
                SubscriptionOAuthProvider.OPENAI_CODEX -> client.loginCodex(promptHandler)
                SubscriptionOAuthProvider.XAI_GROK -> client.loginGrok(promptHandler)
            }
        } catch (cancelled: CancellationException) {
            _loginState.value = ProviderOAuthLoginState.Idle
            throw cancelled
        } catch (error: Throwable) {
            _loginState.value = ProviderOAuthLoginState.Failed(provider, error.message ?: "登录失败")
            throw error
        }

        lock.withLock {
            gen.incrementAndGet()
            storage.save(cred)
            refreshSummariesLocked()
        }
        _loginState.value = ProviderOAuthLoginState.Idle
        return _summaries.value.getValue(provider)
    }

    suspend fun logout(provider: SubscriptionOAuthProvider) {
        mutexFor(provider).withLock {
            genFor(provider).incrementAndGet()
            inFlightRefreshes.remove(provider)
            storage.delete(provider.providerId)
            refreshSummariesLocked()
        }
        _loginState.value = ProviderOAuthLoginState.Idle
    }

    suspend fun syncModels(provider: SubscriptionOAuthProvider): List<String> {
        val cred = validCredential(provider, forceRefresh = false)
        return client.fetchAccountModels(provider, cred)
    }

    suspend fun prepareAuthorizedModel(model: ModelConfig, forceRefresh: Boolean = false): ModelConfig {
        val provider = SubscriptionOAuthProvider.resolve(model.provider, model.baseUrl) ?: return model
        validateApiTarget(provider, model.baseUrl)
        val cred = validCredential(provider, forceRefresh)
        val mergedHeaders = buildCustomHeaders(model.customHeaders, provider, cred)
        return model.copy(
            apiKey = cred.accessToken,
            apiKeys = listOf(cred.accessToken),
            responseApiEnabled = true,
            customHeaders = mergedHeaders,
        )
    }

    internal suspend fun validCredential(
        provider: SubscriptionOAuthProvider,
        forceRefresh: Boolean,
    ): ProviderOAuthCredential {
        val currentBeforeLock = storage.loadAll()[provider.providerId]
            ?: throw IllegalStateException("请先登录 ${provider.displayName} 订阅账号")
        val now = nowMs()
        if (!forceRefresh && currentBeforeLock.expiresAtMs > now + REFRESH_SKEW_MS) {
            return currentBeforeLock
        }

        val lock = mutexFor(provider)
        var capturedGen = 0L
        var refreshToken = ""
        var leaderDeferred: CompletableDeferred<ProviderOAuthCredential>? = null
        var joinDeferred: CompletableDeferred<ProviderOAuthCredential>? = null

        lock.withLock {
            capturedGen = genFor(provider).get()
            val latest = storage.loadAll()[provider.providerId]
                ?: throw IllegalStateException("请先登录 ${provider.displayName} 订阅账号")
            if (!forceRefresh && latest.expiresAtMs > nowMs() + REFRESH_SKEW_MS) {
                return latest
            }
            val existing = inFlightRefreshes[provider]
            if (existing != null && existing.isActive) {
                joinDeferred = existing
            } else {
                refreshToken = latest.refreshToken?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("${provider.displayName} 登录已过期且无刷新令牌，请重新登录")
                val created = CompletableDeferred<ProviderOAuthCredential>()
                inFlightRefreshes[provider] = created
                leaderDeferred = created
            }
        }

        joinDeferred?.let { return it.await() }
        val deferred = leaderDeferred!!
        return try {
            val refreshed = client.refresh(provider, refreshToken)
            lock.withLock {
                inFlightRefreshes.remove(provider, deferred)
                if (genFor(provider).get() != capturedGen) {
                    val stale = IllegalStateException("${provider.displayName} 登录已退出，刷新结果已丢弃")
                    deferred.completeExceptionally(stale)
                    throw stale
                }
                storage.save(refreshed)
                refreshSummariesLocked()
                deferred.complete(refreshed)
                refreshed
            }
        } catch (terminal: ProviderOAuthTerminalException) {
            lock.withLock {
                inFlightRefreshes.remove(provider, deferred)
                if (genFor(provider).get() == capturedGen) {
                    storage.delete(provider.providerId)
                    refreshSummariesLocked()
                }
            }
            deferred.completeExceptionally(terminal)
            throw terminal
        } catch (other: Throwable) {
            inFlightRefreshes.remove(provider, deferred)
            deferred.completeExceptionally(other)
            throw other
        }
    }

    private fun validateApiTarget(provider: SubscriptionOAuthProvider, baseUrl: String) {
        val url = baseUrl.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("${provider.displayName} 接口地址格式无效：${baseUrl.take(80)}")
        val host = url.host.lowercase()
        val path = url.encodedPath
        val prefix = provider.allowedApiPathPrefix
        val pathAllowed = path == prefix || path.startsWith("$prefix/")
        require(
            url.scheme == "https" &&
                url.port == 443 &&
                url.username.isEmpty() &&
                url.password.isEmpty() &&
                host in provider.allowedApiHosts &&
                pathAllowed,
        ) {
            "${provider.displayName} 订阅令牌仅允许发送至官方端点 (${provider.allowedApiHosts.joinToString()}$prefix)，拒绝发送至：${baseUrl.take(80)}"
        }
    }

    private fun buildCustomHeaders(
        existing: String,
        provider: SubscriptionOAuthProvider,
        cred: ProviderOAuthCredential,
    ): String {
        val filtered = existing.lineSequence()
            .filter { it.isNotBlank() }
            .filterNot {
                val lower = it.trim().lowercase()
                lower.startsWith("authorization:") || lower.startsWith("chatgpt-account-id:")
            }
            .toMutableList()
        if (provider == SubscriptionOAuthProvider.OPENAI_CODEX) {
            val accountId = cred.accountId?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Codex 凭据缺少工作区 accountId，请重新登录")
            filtered += "ChatGPT-Account-Id: $accountId"
        }
        return filtered.joinToString("\n")
    }

    private fun refreshSummariesLocked() {
        _summaries.value = buildSummaries(storage.loadAll())
    }

    private fun mutexFor(provider: SubscriptionOAuthProvider): Mutex =
        mutexes.getOrPut(provider) { Mutex() }

    private fun genFor(provider: SubscriptionOAuthProvider): AtomicLong =
        generations.getOrPut(provider) { AtomicLong(0L) }

    private fun buildSummaries(stored: Map<String, ProviderOAuthCredential>): Map<SubscriptionOAuthProvider, ProviderOAuthAccountSummary> =
        SubscriptionOAuthProvider.entries.associateWith { provider ->
            val cred = stored[provider.providerId]
            if (cred == null) {
                ProviderOAuthAccountSummary(provider = provider, signedIn = false)
            } else {
                ProviderOAuthAccountSummary(
                    provider = provider,
                    signedIn = true,
                    email = cred.email,
                    displayName = cred.displayName,
                    accountId = cred.accountId,
                    needsReauth = cred.accessToken.isBlank() ||
                        (provider == SubscriptionOAuthProvider.OPENAI_CODEX && cred.accountId.isNullOrBlank()),
                )
            }
        }

    companion object {
        const val REFRESH_SKEW_MS = 60_000L
    }
}
