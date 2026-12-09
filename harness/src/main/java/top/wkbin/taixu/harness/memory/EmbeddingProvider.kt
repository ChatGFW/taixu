package top.wkbin.taixu.harness.memory

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class EmbeddingEndpointConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String = "",
)

interface MemoryEmbeddingProvider {
    val providerKey: String
    suspend fun embed(texts: List<String>): List<FloatArray>?
}

object LocalFallbackEmbeddingProvider : MemoryEmbeddingProvider {
    override val providerKey: String = LocalSemanticVectorizer.PROVIDER_KEY

    override suspend fun embed(texts: List<String>): List<FloatArray> =
        texts.map { LocalSemanticVectorizer.embed(it) }
}

/**
 * 可选 OpenAI `/v1/embeddings` 远程向量适配器：
 * - 短超时（connect 1.5s / read & call 2.5s），绝不拖慢主对话轮次；
 * - 内置连续 2 次失败即熔断 60 秒的降级保护，失败后由调用方无感回退本地零模型向量。
 */
class OpenAiCompatibleEmbeddingProvider(
    okHttpClient: OkHttpClient,
    private val json: Json,
) {
    private val shortTimeoutClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(1_500L, TimeUnit.MILLISECONDS)
        .readTimeout(2_500L, TimeUnit.MILLISECONDS)
        .writeTimeout(2_500L, TimeUnit.MILLISECONDS)
        .callTimeout(2_500L, TimeUnit.MILLISECONDS)
        .build()

    private val consecutiveFailures = AtomicInteger(0)
    private val openUntilEpochMs = AtomicLong(0L)

    fun providerKeyFor(config: EmbeddingEndpointConfig): String =
        "openai:${config.baseUrl.trim().trimEnd('/')}:${config.model.trim()}"

    fun isCircuitOpen(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < openUntilEpochMs.get()

    suspend fun embed(
        texts: List<String>,
        config: EmbeddingEndpointConfig,
        nowMs: Long = System.currentTimeMillis(),
    ): List<FloatArray>? {
        if (texts.isEmpty()) return emptyList()
        val endpoint = resolveEmbeddingsUrl(config.baseUrl) ?: return null
        val model = config.model.trim()
        if (model.isEmpty() || isCircuitOpen(nowMs)) return null

        val payload = json.encodeToString(
            EmbeddingRequestPayload.serializer(),
            EmbeddingRequestPayload(model = model, input = texts),
        )
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        if (config.apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
        }

        val vectors = withContext(Dispatchers.IO) {
            runCatching {
                shortTimeoutClient.newCall(requestBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body.string()
                    val parsed = json.decodeFromString(EmbeddingResponsePayload.serializer(), body)
                    if (parsed.data.size != texts.size) return@use null
                    val sorted = parsed.data.sortedBy { it.index }
                    val normalized = sorted.map { item ->
                        if (item.embedding.isEmpty()) return@use null
                        LocalSemanticVectorizer.l2Normalize(item.embedding.toFloatArray())
                    }
                    normalized
                }
            }.getOrNull()
        }

        if (vectors != null) {
            consecutiveFailures.set(0)
            openUntilEpochMs.set(0L)
            return vectors
        }

        if (consecutiveFailures.incrementAndGet() >= CIRCUIT_FAILURE_THRESHOLD) {
            openUntilEpochMs.set(System.currentTimeMillis() + CIRCUIT_COOLDOWN_MS)
        }
        return null
    }

    internal fun resolveEmbeddingsUrl(rawBaseUrl: String): String? {
        val cleaned = rawBaseUrl.trim().trimEnd('/')
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) return null
        return if (cleaned.endsWith("/embeddings")) cleaned else "$cleaned/embeddings"
    }

    @Serializable
    private data class EmbeddingRequestPayload(
        val model: String,
        val input: List<String>,
    )

    @Serializable
    private data class EmbeddingResponsePayload(
        val data: List<EmbeddingDatum> = emptyList(),
    )

    @Serializable
    private data class EmbeddingDatum(
        val index: Int = 0,
        val embedding: List<Float> = emptyList(),
    )

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val CIRCUIT_FAILURE_THRESHOLD = 2
        const val CIRCUIT_COOLDOWN_MS = 60_000L
    }
}
