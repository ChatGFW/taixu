package top.wkbin.taixu.harness.audio

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class SttEndpointConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String = "",
)

sealed interface TranscriptionOutcome {
    data class Success(val text: String) : TranscriptionOutcome
    data class Failure(val message: String) : TranscriptionOutcome
}

/**
 * OpenAI 兼容 `/v1/audio/transcriptions` 语音转文字客户端（适配硅基流动 SenseVoiceSmall、OpenAI Whisper 等）：
 * 零本地模型体积，复用既有 [OkHttpClient] 与 [Json]，国行手机无需安装 Google 服务即可使用。
 */
class OpenAiAudioTranscriptionClient(
    okHttpClient: OkHttpClient,
    private val json: Json,
) {
    private val client: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
        .readTimeout(15_000L, TimeUnit.MILLISECONDS)
        .writeTimeout(15_000L, TimeUnit.MILLISECONDS)
        .callTimeout(20_000L, TimeUnit.MILLISECONDS)
        .build()

    suspend fun transcribe(
        wavBytes: ByteArray,
        config: SttEndpointConfig,
    ): TranscriptionOutcome {
        val url = resolveTranscriptionsUrl(config.baseUrl)
            ?: return TranscriptionOutcome.Failure("语音接口地址需以 http:// 或 https:// 开头")
        val model = config.model.trim()
        if (model.isEmpty()) {
            return TranscriptionOutcome.Failure("请填写语音识别模型名")
        }
        if (wavBytes.size <= 44) {
            return TranscriptionOutcome.Failure("说话时间太短")
        }

        val lang = if (Locale.getDefault().language == "en") "en" else "zh"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "voice.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType()),
            )
            .addFormDataPart("model", model)
            .addFormDataPart("language", lang)
            .build()

        val reqBuilder = Request.Builder()
            .url(url)
            .post(body)
            .header("Accept", "application/json")
        if (config.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
        }

        return withContext(Dispatchers.IO) {
            try {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body.string()
                    if (!resp.isSuccessful) {
                        val hint = when (resp.code) {
                            401, 403 -> "语音接口认证失败（HTTP ${resp.code}）"
                            404 -> "语音接口路径无效（HTTP 404）"
                            else -> "语音服务返回 HTTP ${resp.code}"
                        }
                        return@withContext TranscriptionOutcome.Failure(hint)
                    }
                    val text = runCatching {
                        json.decodeFromString(TranscriptionResponse.serializer(), raw).text
                    }.getOrNull()?.trim().orEmpty()
                    if (text.isEmpty()) {
                        TranscriptionOutcome.Failure("没听清，再说一次？")
                    } else {
                        TranscriptionOutcome.Success(text)
                    }
                }
            } catch (t: Throwable) {
                TranscriptionOutcome.Failure("语音转写失败：${t.message ?: t::class.simpleName}")
            }
        }
    }

    internal fun resolveTranscriptionsUrl(rawBaseUrl: String): String? {
        val cleaned = rawBaseUrl.trim().trimEnd('/')
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) return null
        return if (cleaned.endsWith("/transcriptions")) cleaned else "$cleaned/audio/transcriptions"
    }

    @Serializable
    private data class TranscriptionResponse(
        val text: String = "",
    )
}
