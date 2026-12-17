package top.wkbin.taixu.harness.gemini

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Response
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ChatResult
import top.wkbin.taixu.harness.LlmApiAdapter
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ProviderClient
import top.wkbin.taixu.harness.ProviderStreamIo
import top.wkbin.taixu.harness.StreamBudget
import top.wkbin.taixu.harness.ToolCallStreamProgress
import top.wkbin.taixu.harness.awaitFirstEventTimeout
import top.wkbin.taixu.harness.core.LlmApi
import top.wkbin.taixu.harness.firstEventTimeoutMs
import top.wkbin.taixu.harness.observeStreamActivity
import top.wkbin.taixu.harness.streamFailure

/** Google AI Studio 原生 Gemini GenerateContent 协议适配器。 */
internal class GeminiApi(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
) : LlmApiAdapter {
    override val api = LlmApi.GEMINI_GENERATE_CONTENT

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun chat(model: ModelConfig, messages: List<ApiMessage>): ChatResult =
        withContext(Dispatchers.IO) {
            val call = okHttpClient.newCall(GeminiRequestBuilder.buildRequest(model, messages, stream = false, json = json))
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion(onCancelling = true) { call.cancel() }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw mapFailure(response)
                    val body = response.body.string()
                    if (!ProviderClient.looksLikeJsonResponse(body)) {
                        throw IllegalStateException(ProviderClient.formatHttpErrorMessage(response.code, body))
                    }
                    val decoder = GeminiResponseDecoder(json, budget = StreamBudget())
                    decoder.acceptChunk(body)
                    decoder.finish(stream = false)
                }
            } finally {
                cancelHandle?.dispose()
            }
        }

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun chatStream(
        model: ModelConfig,
        messages: List<ApiMessage>,
        onReasoning: (String) -> Unit,
        onToolProgress: (ToolCallStreamProgress) -> Unit,
        onDelta: (String) -> Unit,
    ): ChatResult = withContext(Dispatchers.IO) {
        val call = okHttpClient.newCall(GeminiRequestBuilder.buildRequest(model, messages, stream = true, json = json))
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion(onCancelling = true) { call.cancel() }
        val firstEventTimeoutMs = firstEventTimeoutMs(messages, model)
        val firstEventState = AtomicInteger(ProviderClient.FIRST_EVENT_WAITING)
        val firstEventWatchdog = launch { awaitFirstEventTimeout(firstEventTimeoutMs, firstEventState) { call.cancel() } }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw mapFailure(response)
                val source = response.body.source()
                val decoder = GeminiResponseDecoder(json, onReasoning, onToolProgress, onDelta, StreamBudget())
                val eventBuf = StringBuilder()
                fun flushEvent() {
                    val payload = eventBuf.toString().trim()
                    eventBuf.clear()
                    if (payload.isEmpty() || payload == "[DONE]") return
                    if (decoder.acceptChunk(payload) &&
                        firstEventState.compareAndSet(ProviderClient.FIRST_EVENT_WAITING, ProviderClient.FIRST_EVENT_RECEIVED)
                    ) {
                        firstEventWatchdog.cancel()
                    }
                }
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    observeStreamActivity(line, firstEventState, firstEventWatchdog)
                    when {
                        line.isBlank() -> flushEvent()
                        line.startsWith("data:") -> {
                            val data = line.removePrefix("data:").trimStart()
                            if (eventBuf.isNotEmpty()) eventBuf.append('\n')
                            eventBuf.append(data)
                        }
                    }
                }
                flushEvent()
                decoder.finish(stream = true)
            }
        } catch (io: IOException) {
            throw streamFailure(io, firstEventState.get(), firstEventTimeoutMs, okHttpClient.readTimeoutMillis.toLong())
        } finally {
            firstEventWatchdog.cancel()
            cancelHandle?.dispose()
        }
    }

    private fun mapFailure(response: Response): Exception {
        val rawBody = ProviderStreamIo.readUtf8Bounded(response.body.source(), 16_384).first
        if (response.code in setOf(401, 402, 403, 429)) {
            return ProviderClient.rateLimitException(response.code, rawBody, response.header("Retry-After"))
        }
        if (response.code in 500..599) {
            return ProviderClient.transientHttpException(response.code, rawBody, response.header("Retry-After"))
        }
        return ProviderClient.contextOverflowException(response.code, rawBody)
    }
}
