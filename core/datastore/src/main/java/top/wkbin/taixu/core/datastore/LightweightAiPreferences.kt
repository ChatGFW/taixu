package top.wkbin.taixu.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import top.wkbin.taixu.core.security.SecretManager

enum class VadSensitivity(val id: String, val label: String) {
    SENSITIVE("sensitive", "灵敏"),
    BALANCED("balanced", "均衡"),
    STRICT("strict", "抗噪"),
    ;

    companion object {
        fun fromId(id: String?): VadSensitivity =
            entries.firstOrNull { it.id == id?.trim()?.lowercase() } ?: BALANCED
    }
}

data class LightweightAiConfig(
    val vadEnabled: Boolean = false,
    val vadSensitivity: VadSensitivity = VadSensitivity.BALANCED,
    val vadBargeInTts: Boolean = true,
    val hybridMemoryEnabled: Boolean = true,
    val embeddingBaseUrl: String = "",
    val embeddingModel: String = "",
    val embeddingApiKey: String = "",
    val sttBaseUrl: String = "",
    val sttModel: String = "",
    val sttApiKey: String = "",
) {
    val hasRemoteEmbedding: Boolean
        get() = embeddingBaseUrl.isNotBlank() && embeddingModel.isNotBlank()

    val hasRemoteStt: Boolean
        get() = sttBaseUrl.isNotBlank() && sttModel.isNotBlank()
}

/**
 * 轻量端侧 AI 能力偏好：
 * - 纯算法零包体语音 VAD 开关、灵敏度与朗读打断（Barge-in）；
 * - 混合语义记忆召回开关与可选远程 OpenAI 兼容 `/v1/embeddings` 端点；
 * - API Key 经 [SecretManager] AES-GCM 加密后落盘，绝不以明文存入 DataStore。
 */
class LightweightAiPreferences(
    private val dataStore: DataStore<Preferences>,
    private val secretManager: SecretManager,
) {
    constructor(context: Context, secretManager: SecretManager) : this(
        dataStore = context.applicationContext.settingsDataStore,
        secretManager = secretManager,
    )

    val config: Flow<LightweightAiConfig> = dataStore.data.map { prefs ->
        val encryptedKey = prefs[EMBEDDING_API_KEY_ENC].orEmpty()
        val apiKey = if (encryptedKey.isBlank()) {
            ""
        } else {
            secretManager.decrypt(encryptedKey).orEmpty()
        }
        val encryptedSttKey = prefs[STT_API_KEY_ENC].orEmpty()
        val sttKey = if (encryptedSttKey.isBlank()) {
            ""
        } else {
            secretManager.decrypt(encryptedSttKey).orEmpty()
        }
        LightweightAiConfig(
            vadEnabled = prefs[VAD_ENABLED] ?: false,
            vadSensitivity = VadSensitivity.fromId(prefs[VAD_SENSITIVITY]),
            vadBargeInTts = prefs[VAD_BARGE_IN_TTS] ?: true,
            hybridMemoryEnabled = prefs[HYBRID_MEMORY_ENABLED] ?: true,
            embeddingBaseUrl = prefs[EMBEDDING_BASE_URL].orEmpty().trim(),
            embeddingModel = prefs[EMBEDDING_MODEL].orEmpty().trim(),
            embeddingApiKey = apiKey,
            sttBaseUrl = prefs[STT_BASE_URL].orEmpty().trim(),
            sttModel = prefs[STT_MODEL].orEmpty().trim(),
            sttApiKey = sttKey,
        )
    }

    suspend fun setVadEnabled(enabled: Boolean) {
        dataStore.edit { it[VAD_ENABLED] = enabled }
    }

    suspend fun setVadSensitivity(sensitivity: VadSensitivity) {
        dataStore.edit { it[VAD_SENSITIVITY] = sensitivity.id }
    }

    suspend fun setVadBargeInTts(enabled: Boolean) {
        dataStore.edit { it[VAD_BARGE_IN_TTS] = enabled }
    }

    suspend fun setHybridMemoryEnabled(enabled: Boolean) {
        dataStore.edit { it[HYBRID_MEMORY_ENABLED] = enabled }
    }

    suspend fun setEmbeddingConfig(
        baseUrl: String,
        model: String,
        apiKey: String,
    ) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val cleanModel = model.trim()
        val cleanKey = apiKey.trim()
        val encryptedKey = if (cleanKey.isBlank()) "" else secretManager.encrypt(cleanKey)
        dataStore.edit { prefs ->
            prefs[EMBEDDING_BASE_URL] = cleanUrl
            prefs[EMBEDDING_MODEL] = cleanModel
            prefs[EMBEDDING_API_KEY_ENC] = encryptedKey
        }
    }

    suspend fun clearEmbeddingConfig() {
        dataStore.edit { prefs ->
            prefs.remove(EMBEDDING_BASE_URL)
            prefs.remove(EMBEDDING_MODEL)
            prefs.remove(EMBEDDING_API_KEY_ENC)
        }
    }

    suspend fun setSttConfig(
        baseUrl: String,
        model: String,
        apiKey: String,
    ) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val cleanModel = model.trim()
        val cleanKey = apiKey.trim()
        val encryptedKey = if (cleanKey.isBlank()) "" else secretManager.encrypt(cleanKey)
        dataStore.edit { prefs ->
            prefs[STT_BASE_URL] = cleanUrl
            prefs[STT_MODEL] = cleanModel
            prefs[STT_API_KEY_ENC] = encryptedKey
        }
    }

    suspend fun clearSttConfig() {
        dataStore.edit { prefs ->
            prefs.remove(STT_BASE_URL)
            prefs.remove(STT_MODEL)
            prefs.remove(STT_API_KEY_ENC)
        }
    }

    private companion object {
        val VAD_ENABLED = booleanPreferencesKey("lightweight_vad_enabled")
        val VAD_SENSITIVITY = stringPreferencesKey("lightweight_vad_sensitivity")
        val VAD_BARGE_IN_TTS = booleanPreferencesKey("lightweight_vad_barge_in_tts")
        val HYBRID_MEMORY_ENABLED = booleanPreferencesKey("lightweight_hybrid_memory_enabled")
        val EMBEDDING_BASE_URL = stringPreferencesKey("lightweight_embedding_base_url")
        val EMBEDDING_MODEL = stringPreferencesKey("lightweight_embedding_model")
        val EMBEDDING_API_KEY_ENC = stringPreferencesKey("lightweight_embedding_api_key_enc")
        val STT_BASE_URL = stringPreferencesKey("lightweight_stt_base_url")
        val STT_MODEL = stringPreferencesKey("lightweight_stt_model")
        val STT_API_KEY_ENC = stringPreferencesKey("lightweight_stt_api_key_enc")
    }
}
