package top.wkbin.taixu.core.datastore

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.security.SecretManager

@Serializable
data class GuiSecretMeta(
    val id: String,
    val label: String = "",
    val updatedAt: Long = 0L,
) {
    fun validate() {
        require(SECRET_ID_PATTERN.matches(id)) {
            "凭据 ID 需为 1..48 位字母、数字、下划线或连字符（如 login_pwd）"
        }
        require(label.length <= MAX_LABEL_CHARS && '\u0000' !in label) {
            "备注不超过 $MAX_LABEL_CHARS 字符"
        }
    }

    companion object {
        val SECRET_ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,48}$")
        const val MAX_LABEL_CHARS = 64
        const val MAX_SECRET_CHARS = 512
        const val MAX_ENTRIES = 64
    }
}

/**
 * 零明文 GUI 凭据保险箱（对齐 Twoyi 0.7.5 `available_secrets` + `type_secret(secret_id)`）：
 * - 模型与提示词只允许看到 [GuiSecretMeta.id] 与可选备注，绝不接触明文；
 * - 执行器在本地按 `secret_id` 取出明文填入焦点框，并对轨迹/工具输出做 `[secret:<id>]` 掩码；
 * - 整份快照使用 [SecretManager] AES/GCM 加密，原子写入 `noBackupFilesDir/gui-secrets.enc`，排除系统备份。
 */
interface GuiSecretVault {
    val entries: StateFlow<List<GuiSecretMeta>>
    fun availableIds(): List<GuiSecretMeta> = entries.value
    suspend fun resolveSecret(id: String): String?
    suspend fun listPlaintextEntries(): List<Pair<String, String>>
    suspend fun put(id: String, label: String, secret: String)
    suspend fun remove(id: String)
}

class EncryptedGuiSecretVault internal constructor(
    private val file: AtomicFile,
    private val encrypt: (String) -> String,
    private val decrypt: (String) -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) : GuiSecretVault {

    constructor(context: Context, secrets: SecretManager) : this(
        file = AtomicFile(File(context.noBackupFilesDir, "gui-secrets.enc")),
        encrypt = secrets::encrypt,
        decrypt = secrets::decrypt,
    )

    @Serializable
    private data class StoredEntry(
        val meta: GuiSecretMeta,
        val secret: String,
    )

    @Serializable
    private data class Snapshot(
        val entries: List<StoredEntry> = emptyList(),
    )

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private var snapshot: Snapshot = loadInitial()
    private val entriesFlow = MutableStateFlow(snapshot.entries.map { it.meta })
    override val entries: StateFlow<List<GuiSecretMeta>> = entriesFlow.asStateFlow()

    override suspend fun resolveSecret(id: String): String? = mutex.withLock {
        val trimmed = id.trim()
        snapshot.entries.firstOrNull { it.meta.id == trimmed }?.secret
    }

    override suspend fun listPlaintextEntries(): List<Pair<String, String>> = mutex.withLock {
        snapshot.entries.map { it.meta.id to it.secret }
    }

    override suspend fun put(id: String, label: String, secret: String) = withContext(Dispatchers.IO) {
        val cleanId = id.trim()
        val cleanLabel = label.trim()
        val meta = GuiSecretMeta(id = cleanId, label = cleanLabel, updatedAt = clock()).also { it.validate() }
        require(secret.isNotEmpty() && secret.length <= GuiSecretMeta.MAX_SECRET_CHARS && '\u0000' !in secret) {
            "凭据内容需为 1..${GuiSecretMeta.MAX_SECRET_CHARS} 字符且不含 NUL"
        }
        mutex.withLock {
            val remaining = snapshot.entries.filterNot { it.meta.id == cleanId }
            require(remaining.size < GuiSecretMeta.MAX_ENTRIES) {
                "最多保存 ${GuiSecretMeta.MAX_ENTRIES} 条 GUI 凭据"
            }
            val next = Snapshot((remaining + StoredEntry(meta, secret)).sortedBy { it.meta.id })
            writeSnapshot(next)
            snapshot = next
            entriesFlow.value = next.entries.map { it.meta }
        }
    }

    override suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val cleanId = id.trim()
        mutex.withLock {
            val next = Snapshot(snapshot.entries.filterNot { it.meta.id == cleanId })
            writeSnapshot(next)
            snapshot = next
            entriesFlow.value = next.entries.map { it.meta }
        }
    }

    private fun loadInitial(): Snapshot = runCatching {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) {
            return Snapshot()
        }
        val encrypted = file.openRead().use { stream ->
            require(stream.available() <= MAX_ARCHIVE_BYTES)
            String(stream.readBytes(), Charsets.UTF_8)
        }
        val plaintext = checkNotNull(decrypt(encrypted)) { "解密 GUI 凭据存档失败" }
        json.decodeFromString(Snapshot.serializer(), plaintext).also { decoded ->
            require(decoded.entries.size <= GuiSecretMeta.MAX_ENTRIES)
            require(decoded.entries.map { it.meta.id }.distinct().size == decoded.entries.size)
            decoded.entries.forEach { it.meta.validate() }
        }
    }.getOrDefault(Snapshot())

    private fun writeSnapshot(next: Snapshot) {
        file.baseFile.parentFile?.mkdirs()
        val bytes = encrypt(json.encodeToString(Snapshot.serializer(), next)).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_ARCHIVE_BYTES) { "GUI 凭据存档超过大小上限" }
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (t: Throwable) {
            file.failWrite(stream)
            throw t
        }
    }

    private companion object {
        const val MAX_ARCHIVE_BYTES = 512 * 1024
    }
}
