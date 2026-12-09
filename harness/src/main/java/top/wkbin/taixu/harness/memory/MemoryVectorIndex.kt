package top.wkbin.taixu.harness.memory

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class MemoryVectorItem(
    val id: String,
    val text: String,
    val updatedAt: Long,
)

data class VectorIndexStats(
    val entryCount: Int,
    val lastProviderKey: String,
)

/**
 * 轻量文件级记忆向量缓存：
 * - 不新增 Room schema 与迁移，直接以原子写入持久化于 `<filesDir>/memory_vectors/index.json`；
 * - 按 `(id, contentSha256, providerKey)` 精确命中缓存，仅增量计算新增或内容变更的记忆；
 * - 超出 [maxEntries] 按最近更新时间淘汰旧条目。
 */
class MemoryVectorIndex(
    filesDir: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    internal var maxEntries: Int = DEFAULT_MAX_ENTRIES
    private val indexFile = File(File(filesDir, "memory_vectors"), "index.json")
    private val mutex = Mutex()
    private var loaded: Boolean = false
    private val entries = LinkedHashMap<String, CachedVectorEntry>()
    private var lastProviderKey: String = ""

    suspend fun getOrCompute(
        items: List<MemoryVectorItem>,
        providerKey: String,
        computeMissing: suspend (List<String>) -> List<FloatArray>?,
    ): Map<String, FloatArray>? = mutex.withLock {
        ensureLoadedLocked()
        if (items.isEmpty()) return@withLock emptyMap()

        val result = LinkedHashMap<String, FloatArray>(items.size)
        val missing = mutableListOf<Triple<MemoryVectorItem, String, FloatArray?>>()

        for (item in items) {
            val hash = sha256Hex(item.text)
            val cached = entries[item.id]
            if (cached != null && cached.contentHash == hash && cached.providerKey == providerKey) {
                result[item.id] = cached.vector.toFloatArray()
            } else {
                missing.add(Triple(item, hash, null))
            }
        }

        if (missing.isEmpty()) {
            lastProviderKey = providerKey
            return@withLock result
        }

        val computed = computeMissing(missing.map { it.first.text }) ?: return@withLock null
        if (computed.size != missing.size) return@withLock null

        val now = System.currentTimeMillis()
        missing.forEachIndexed { idx, (item, hash, _) ->
            val vec = computed[idx]
            result[item.id] = vec
            entries[item.id] = CachedVectorEntry(
                id = item.id,
                contentHash = hash,
                providerKey = providerKey,
                updatedAt = maxOf(item.updatedAt, now),
                vector = vec.toList(),
            )
        }
        lastProviderKey = providerKey
        evictIfNeededLocked()
        persistLocked()
        result
    }

    suspend fun clear() = mutex.withLock {
        entries.clear()
        loaded = true
        lastProviderKey = ""
        withContext(Dispatchers.IO) {
            runCatching { indexFile.delete() }
        }
    }

    suspend fun stats(): VectorIndexStats = mutex.withLock {
        ensureLoadedLocked()
        VectorIndexStats(
            entryCount = entries.size,
            lastProviderKey = lastProviderKey,
        )
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        val loadedDoc = withContext(Dispatchers.IO) {
            if (!indexFile.isFile) return@withContext null
            runCatching {
                json.decodeFromString(PersistedVectorIndex.serializer(), indexFile.readText())
            }.getOrNull()
        }
        entries.clear()
        if (loadedDoc != null) {
            lastProviderKey = loadedDoc.lastProviderKey
            for (entry in loadedDoc.entries) {
                if (entry.id.isNotBlank() && entry.vector.isNotEmpty()) {
                    entries[entry.id] = entry
                }
            }
        }
        loaded = true
    }

    private fun evictIfNeededLocked() {
        if (entries.size <= maxEntries) return
        val keep = entries.values
            .sortedByDescending { it.updatedAt }
            .take(maxEntries)
        entries.clear()
        for (item in keep) {
            entries[item.id] = item
        }
    }

    private suspend fun persistLocked() {
        val snapshot = PersistedVectorIndex(
            version = 1,
            lastProviderKey = lastProviderKey,
            entries = entries.values.toList(),
        )
        val encoded = json.encodeToString(PersistedVectorIndex.serializer(), snapshot)
        withContext(Dispatchers.IO) {
            runCatching {
                val parent = indexFile.parentFile ?: return@runCatching
                if (!parent.exists()) parent.mkdirs()
                val tmp = File(parent, "index.json.tmp")
                tmp.writeText(encoded)
                runCatching {
                    Files.move(
                        tmp.toPath(),
                        indexFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }.getOrElse {
                    Files.move(
                        tmp.toPath(),
                        indexFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
        }
    }

    private fun sha256Hex(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            for (b in bytes) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    @Serializable
    private data class PersistedVectorIndex(
        val version: Int = 1,
        val lastProviderKey: String = "",
        val entries: List<CachedVectorEntry> = emptyList(),
    )

    @Serializable
    private data class CachedVectorEntry(
        val id: String,
        val contentHash: String,
        val providerKey: String,
        val updatedAt: Long,
        val vector: List<Float>,
    )

    private companion object {
        const val DEFAULT_MAX_ENTRIES = 2048
    }
}
