package top.wkbin.taixu.harness

import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import top.wkbin.taixu.core.network.InFlightLlmCallTracker
import top.wkbin.taixu.core.network.NetworkChangeAbortInterceptor
import top.wkbin.taixu.core.network.NetworkSwitchedIOException
import top.wkbin.taixu.harness.bot.TaskBudgetGuard
import top.wkbin.taixu.harness.core.LlmApi
import top.wkbin.taixu.harness.diagnostics.withRequestDiagnostics
import top.wkbin.taixu.harness.metrics.GlobalModelUsageMeter
import top.wkbin.taixu.harness.metrics.MeteredLlmApiAdapter
import top.wkbin.taixu.harness.metrics.ModelUsageSink
import top.wkbin.taixu.harness.oauth.ProviderOAuthManager

/** Request policy shared by every wire API; independent of persisted model selection. */
internal class ProviderTransport(
    client: OkHttpClient,
    json: Json,
    private val budgetGuard: TaskBudgetGuard? = null,
    private val callTracker: InFlightLlmCallTracker? = null,
    private val oauthManager: ProviderOAuthManager? = null,
    private val usageSink: ModelUsageSink = GlobalModelUsageMeter,
    private val adapters: (OkHttpClient) -> LlmApiRegistry = { LlmApiRegistry.builtIn(it, json) },
) {
    private val keys = ApiKeyScheduler()
    // Total timeout for ordinary requests; SSE uses read inactivity and first-event watchdogs.
    private val httpClient = client.newBuilder()
        .addInterceptor(ProviderRequestBudget())
        .apply { if (callTracker != null) addInterceptor(NetworkChangeAbortInterceptor(callTracker)) }
        .callTimeout(5 * 60 * 1_000L, TimeUnit.MILLISECONDS)
        .readTimeout(ProviderClient.READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val streamClient = client.newBuilder()
        .addInterceptor(ProviderRequestBudget())
        .apply { if (callTracker != null) addInterceptor(NetworkChangeAbortInterceptor(callTracker)) }
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(REASONING_STREAM_WAIT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val ordinaryApis = adapters(httpClient)
    private val streamApis = adapters(streamClient)
    // 订阅 OAuth 推理请求延迟构建无重定向客户端（避免正常场景多余构造 LlmApiRegistry），防止 3xx 泄露凭据。
    private val oauthHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        httpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }
    private val oauthStreamClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        streamClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }
    private val oauthOrdinaryApis by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { adapters(oauthHttpClient) }
    private val oauthStreamApis by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { adapters(oauthStreamClient) }

    suspend fun chat(
        model: ModelConfig,
        messages: List<ApiMessage>,
        sessionKey: String? = null,
    ): ChatResult {
        val transcript = sanitizeApiTranscript(messages)
        val useOAuthClient = oauthManager?.isSubscriptionProvider(model) == true
        val baseClient = if (useOAuthClient) oauthHttpClient else httpClient
        val baseApis = if (useOAuthClient) oauthOrdinaryApis else ordinaryApis
        suspend fun sendOnce(): ChatResult = executeWithOAuthRetry(model, canRetryOn401 = { true }) { authorizedModel ->
            budgeted(sessionKey, authorizedModel, baseClient) { capped, client ->
                val apis = if (client === baseClient) baseApis else adapters(client)
                request(capped, sessionKey) { selected ->
                    val effective = withResponsesPromptCacheKey(selected, sessionKey)
                    MeteredLlmApiAdapter(apis.forModel(effective), usageSink, sessionKey).chat(effective, transcript)
                }
            }
        }
        val result = try {
            sendOnce()
        } catch (_: NetworkSwitchedIOException) {
            currentCoroutineContext().ensureActive()
            delay(NETWORK_SWITCH_SETTLE_MS)
            sendOnce()
        }
        requireContent(result)
        return result
    }

    suspend fun chatStream(
        model: ModelConfig,
        messages: List<ApiMessage>,
        onReasoning: (String) -> Unit = {},
        onToolProgress: (ToolCallStreamProgress) -> Unit = {},
        onRequest: ((String, String, Long, Collection<String>) -> Unit)? = null,
        sessionKey: String? = null,
        onDelta: (String) -> Unit,
    ): ChatResult {
        val timing = ReasoningTimingTracker()
        val emittedAny = AtomicBoolean(false)
        val timedReasoning: (String) -> Unit = { chunk ->
            emittedAny.set(true)
            timing.onReasoningChunk()
            onReasoning(chunk)
        }
        val trackedToolProgress: (ToolCallStreamProgress) -> Unit = { progress ->
            emittedAny.set(true)
            timing.onContentChunk()
            onToolProgress(progress)
        }
        val timedDelta: (String) -> Unit = { chunk ->
            emittedAny.set(true)
            timing.onContentChunk()
            onDelta(chunk)
        }
        val transcript = sanitizeApiTranscript(messages)
        val useOAuthClient = oauthManager?.isSubscriptionProvider(model) == true
        val baseClient = if (useOAuthClient) oauthStreamClient else streamClient
        val baseRegistry = if (useOAuthClient) oauthStreamApis else streamApis
        suspend fun streamOnce(): ChatResult = executeWithOAuthRetry(model, canRetryOn401 = { !emittedAny.get() }) { authorizedModel ->
            budgeted(sessionKey, authorizedModel, baseClient) { capped, managed ->
                val client = if (onRequest == null) managed else managed.withRequestDiagnostics(onRequest)
                val registry = if (client === baseClient) baseRegistry else adapters(client)
                request(capped, sessionKey) { selected ->
                    val effective = withResponsesPromptCacheKey(selected, sessionKey)
                    MeteredLlmApiAdapter(registry.forModel(effective), usageSink, sessionKey)
                        .chatStream(effective, transcript, timedReasoning, trackedToolProgress, timedDelta)
                }
            }
        }
        val result = try {
            streamOnce()
        } catch (switched: NetworkSwitchedIOException) {
            currentCoroutineContext().ensureActive()
            // 尚未向上层发出任何增量时可在传输层无痕重发一次；若已有增量则抛给上层清空半截流式气泡再重发。
            if (emittedAny.get()) throw switched
            delay(NETWORK_SWITCH_SETTLE_MS)
            streamOnce()
        }
        requireContent(result)
        val reasoningMs = timing.finish()
        return if (reasoningMs != null) result.copy(reasoningMs = reasoningMs) else result
    }

    private fun requireContent(result: ChatResult) {
        if (result.isBlankResponse) throw LlmEmptyResponseException(ProviderClient.EMPTY_RESPONSE_MESSAGE)
    }

    private suspend fun budgeted(session: String?, model: ModelConfig, client: OkHttpClient,
        send: suspend (ModelConfig, OkHttpClient) -> ChatResult): ChatResult {
        val scopedClient = client.withOpenCodeSession(model, session)
        return budgetGuard?.run(session, model, scopedClient) { capped, managed ->
            withContext(BudgetedHttpClientContext(managed)) { send(capped, managed) }
        } ?: send(model, scopedClient)
    }

    private suspend fun request(
        model: ModelConfig,
        sessionKey: String?,
        send: suspend (ModelConfig) -> ChatResult,
    ): ChatResult = try {
        executeWithRotatedApiKey(model, keys, sessionKey, send).also { currentCoroutineContext().ensureActive() }
    } catch (failure: Exception) {
        // Closing a cancelled blocking socket can throw IOException before withContext resumes.
        // Preserve cancellation, instead of exposing a socket failure or retrying a stopped turn.
        currentCoroutineContext().ensureActive()
        throw failure
    }

    private suspend fun executeWithOAuthRetry(
        model: ModelConfig,
        canRetryOn401: () -> Boolean,
        block: suspend (ModelConfig) -> ChatResult,
    ): ChatResult {
        val manager = oauthManager?.takeIf { it.isSubscriptionProvider(model) } ?: return block(model)
        val prepared = manager.prepareAuthorizedModel(model, forceRefresh = false)
        return try {
            block(prepared)
        } catch (firstError: Exception) {
            currentCoroutineContext().ensureActive()
            val isUnauthorized = firstError is LlmRateLimitException && firstError.httpCode == 401
            if (!isUnauthorized || !canRetryOn401()) throw firstError
            val refreshed = manager.prepareAuthorizedModel(model, forceRefresh = true)
            try {
                block(refreshed)
            } catch (secondError: Exception) {
                currentCoroutineContext().ensureActive()
                if (secondError is LlmRateLimitException && secondError.httpCode == 401) {
                    throw IllegalStateException("订阅登录已失效，请重新登录服务商账户。", secondError)
                }
                throw secondError
            }
        }
    }

    private fun withResponsesPromptCacheKey(model: ModelConfig, sessionKey: String?): ModelConfig =
        if (model.api == LlmApi.OPENAI_RESPONSES &&
            model.promptCacheKey == null &&
            !sessionKey.isNullOrBlank() &&
            isOfficialResponsesPromptCacheHost(model.baseUrl)
        ) {
            model.copy(promptCacheKey = responsesPromptCacheKey(sessionKey))
        } else {
            model
        }

    companion object {
        private const val NETWORK_SWITCH_SETTLE_MS = 250L
        private val OFFICIAL_RESPONSES_CACHE_HOSTS = setOf("api.openai.com", "chatgpt.com")

        internal fun isOfficialResponsesPromptCacheHost(baseUrl: String): Boolean {
            val host = runCatching { java.net.URI(baseUrl.trim()).host?.lowercase() }.getOrNull().orEmpty()
            return host in OFFICIAL_RESPONSES_CACHE_HOSTS
        }
    }
}

internal fun responsesPromptCacheKey(sessionKey: String?): String? {
    val trimmed = sessionKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val digest = MessageDigest.getInstance("SHA-256").digest(trimmed.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }
    return "taixu:${hex.take(56)}"
}

/** 将携带 TaskBudgetGuard 网络拦截器的 OkHttpClient 透传给非 HTTP 外部插件 Provider。 */
internal class BudgetedHttpClientContext(val client: OkHttpClient) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BudgetedHttpClientContext>
}
