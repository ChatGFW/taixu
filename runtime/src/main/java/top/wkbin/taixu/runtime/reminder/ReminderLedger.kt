package top.wkbin.taixu.runtime.reminder

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class ReminderState {
    SCHEDULED,
    FIRED,
    CANCELLED,
    MISSED,
}

@Serializable
data class ReminderEntry(
    val id: String,
    val text: String,
    val triggerEpochMs: Long,
    val zoneId: String,
    val localDate: String,
    val localTime: String,
    val state: ReminderState,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Serializable
private data class ReminderLedgerSnapshot(
    val schema: Int = 1,
    val entries: List<ReminderEntry> = emptyList(),
)

/**
 * 持久化离线提醒账本（原子落盘 + 损坏隔离恢复 + 活跃上限裁剪）。
 */
class ReminderLedger(
    private val storageFile: File,
    private val maxActive: Int = 64,
    private val maxTotal: Int = 128,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val entries = linkedMapOf<String, ReminderEntry>()
    private var loaded = false

    @Synchronized
    fun create(
        text: String,
        triggerEpochMs: Long,
        zoneId: String,
        localDate: String,
        localTime: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ReminderEntry {
        ensureLoadedLocked()
        val cleanText = text.trim().replace(Regex("\\s+"), " ").take(240)
        require(cleanText.isNotEmpty()) { "提醒内容不能为空" }
        val activeCount = entries.values.count { it.state == ReminderState.SCHEDULED }
        require(activeCount < maxActive) { "活跃提醒已达上限（$maxActive 条），请先取消不需要的提醒" }

        val entry = ReminderEntry(
            id = UUID.randomUUID().toString().replace("-", "").take(12),
            text = cleanText,
            triggerEpochMs = triggerEpochMs,
            zoneId = zoneId,
            localDate = localDate,
            localTime = localTime,
            state = ReminderState.SCHEDULED,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )
        entries[entry.id] = entry
        trimHistoryLocked()
        persistLocked()
        return entry
    }

    @Synchronized
    fun cancel(id: String, nowMs: Long = System.currentTimeMillis()): ReminderEntry? {
        ensureLoadedLocked()
        val cleanId = id.trim()
        val cur = entries[cleanId] ?: return null
        if (cur.state == ReminderState.CANCELLED) return cur
        val updated = cur.copy(state = ReminderState.CANCELLED, updatedAtMs = nowMs)
        entries[cleanId] = updated
        persistLocked()
        return updated
    }

    @Synchronized
    fun markFired(id: String, nowMs: Long = System.currentTimeMillis()): ReminderEntry? =
        transition(id, ReminderState.FIRED, nowMs)

    @Synchronized
    fun markMissed(id: String, nowMs: Long = System.currentTimeMillis()): ReminderEntry? =
        transition(id, ReminderState.MISSED, nowMs)

    @Synchronized
    fun find(id: String): ReminderEntry? {
        ensureLoadedLocked()
        return entries[id.trim()]
    }

    @Synchronized
    fun listActive(): List<ReminderEntry> {
        ensureLoadedLocked()
        return entries.values
            .filter { it.state == ReminderState.SCHEDULED }
            .sortedBy { it.triggerEpochMs }
    }

    @Synchronized
    fun listRecent(limit: Int = 20): List<ReminderEntry> {
        ensureLoadedLocked()
        return entries.values
            .sortedByDescending { it.updatedAtMs }
            .take(limit.coerceIn(1, 50))
    }

    /** 将所有仍处于 [ReminderState.SCHEDULED] 的条目按当前时间拆分为 `dueMissed` 与 `futureScheduled`。 */
    @Synchronized
    fun partitionForRecovery(nowMs: Long): Pair<List<ReminderEntry>, List<ReminderEntry>> {
        ensureLoadedLocked()
        val active = entries.values.filter { it.state == ReminderState.SCHEDULED }.sortedBy { it.triggerEpochMs }
        val dueMissed = active.filter { it.triggerEpochMs <= nowMs }
        val future = active.filter { it.triggerEpochMs > nowMs }
        return dueMissed to future
    }

    private fun transition(id: String, nextState: ReminderState, nowMs: Long): ReminderEntry? {
        ensureLoadedLocked()
        val cur = entries[id.trim()] ?: return null
        if (cur.state != ReminderState.SCHEDULED) return cur
        val updated = cur.copy(state = nextState, updatedAtMs = nowMs)
        entries[cur.id] = updated
        persistLocked()
        return updated
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!storageFile.isFile) return
        runCatching {
            val raw = storageFile.readText(Charsets.UTF_8)
            val snap = json.decodeFromString<ReminderLedgerSnapshot>(raw)
            snap.entries.forEach { entries[it.id] = it }
        }.onFailure {
            val quarantine = File(storageFile.parentFile, "${storageFile.name}.corrupt-${System.currentTimeMillis()}")
            runCatching { storageFile.renameTo(quarantine) }
            entries.clear()
        }
    }

    private fun trimHistoryLocked() {
        if (entries.size <= maxTotal) return
        val removable = entries.values
            .filter { it.state != ReminderState.SCHEDULED }
            .sortedBy { it.updatedAtMs }
        for (old in removable) {
            if (entries.size <= maxTotal) break
            entries.remove(old.id)
        }
    }

    private fun persistLocked() {
        val parent = storageFile.parentFile ?: return
        check(parent.exists() || parent.mkdirs()) { "无法创建提醒账本目录" }
        val tmp = File(parent, "${storageFile.name}.tmp")
        tmp.writeText(json.encodeToString(ReminderLedgerSnapshot(entries = entries.values.toList())), Charsets.UTF_8)
        Files.move(tmp.toPath(), storageFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
