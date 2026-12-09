package top.wkbin.taixu.runtime.gui

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 手机 GUI 任务中断恢复日志（净室移植自 dsh-Go `PhoneTaskJournal`）。
 *
 * 仅记录逻辑上的任务生命周期标记（不含操作负载、截屏或物理资源清单），用于在应用崩溃或被强杀重启后，
 * 提示用户确认上轮物理操控是否已实际生效，并在未核对或存储损坏前拒绝静默续跑危险动作。
 */
class GuiTaskJournal(
    private val read: () -> String?,
    private val commit: (String) -> Boolean,
    private val processInstance: String = PROCESS_INSTANCE,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Entry(
        val token: String,
        val processInstance: String,
        val taskId: Long,
        val lifecycle: Long,
        val startedAt: Long,
    )

    enum class State {
        LOADING,
        READY,
        ERROR,
        CORRUPT,
    }

    data class Status(
        val version: Int = 1,
        val state: State,
        val interruptedCount: Int,
        val batchToken: String?,
        val error: String?,
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = false }
    private var loaded = false
    private var attempted = false
    private var records = emptyList<Entry>()
    private val failedClears = mutableSetOf<String>()
    private var interruptedBatch = emptySet<String>()
    private var batchToken: String? = null
    private var corruptToken: String? = null
    private var error: String? = null

    @Volatile
    private var statusSnapshot = Status(
        version = 1,
        state = State.LOADING,
        interruptedCount = 0,
        batchToken = null,
        error = null,
    )

    fun status(): Status = statusSnapshot

    fun createEntry(taskId: Long, lifecycle: Long): Entry =
        Entry(
            token = UUID.randomUUID().toString(),
            processInstance = processInstance,
            taskId = taskId,
            lifecycle = lifecycle,
            startedAt = clock(),
        )

    fun load(): Boolean = synchronized(lock) { loadLocked() }

    private fun loadLocked(): Boolean {
        if (loaded) return true
        if (attempted) return false
        attempted = true
        val raw = try {
            read()
        } catch (_: Exception) {
            error = "loadFailed"
            publishLocked()
            return false
        }
        return try {
            records = if (raw == null) emptyList() else decode(raw)
            loaded = true
            error = null
            publishLocked()
            true
        } catch (_: Exception) {
            corruptToken = UUID.randomUUID().toString()
            error = null
            publishLocked()
            false
        }
    }

    fun refusal(): String? = synchronized(lock) {
        if (!loadLocked() || error != null) STORAGE_MESSAGE
        else if (interruptedBatch.isNotEmpty()) INTERRUPTION_MESSAGE
        else null
    }

    fun mark(entry: Entry): Boolean = synchronized(lock) {
        if (!loadLocked() || error != null || interruptedBatch.isNotEmpty()) return false
        if (records.any { it.token == entry.token }) return true
        if (records.size >= MAX_RECORDS) {
            error = "writeFailed"
            publishLocked()
            return false
        }
        writeLocked(records + entry)
    }

    /** 确认任务体与严格清理已完成后调用：即使早先 mark 曾写盘失败，也执行真实提交以抹除潜在残留。 */
    fun clear(entry: Entry): Boolean = synchronized(lock) {
        if (!loadLocked()) return false
        val ok = writeLocked(records.filterNot { it.token == entry.token })
        if (ok) failedClears.remove(entry.token) else failedClears.add(entry.token)
        error = if (ok && failedClears.isEmpty()) null else "writeFailed"
        publishLocked()
        ok
    }

    fun acknowledge(token: String): Boolean = synchronized(lock) {
        if (token == corruptToken) {
            val ok = persist(emptyList())
            if (ok) {
                records = emptyList()
                loaded = true
                corruptToken = null
            }
            error = if (ok) null else "writeFailed"
            publishLocked()
            return ok
        }
        if (!loaded || error != null || token != batchToken || interruptedBatch.isEmpty()) return false
        writeLocked(records.filterNot { it.processInstance != processInstance && it.token in interruptedBatch })
    }

    fun retryStorage(): Boolean = synchronized(lock) {
        if (corruptToken != null) return false
        if (!loaded) {
            attempted = false
            return loadLocked()
        }
        if (error == null) true else writeLocked(records)
    }

    private fun writeLocked(next: List<Entry>): Boolean {
        val ok = persist(next)
        if (ok) {
            records = next
            error = if (failedClears.isEmpty()) null else "writeFailed"
        } else {
            error = "writeFailed"
        }
        publishLocked()
        return ok
    }

    private fun persist(next: List<Entry>): Boolean = try {
        val payload = buildJsonObject {
            put("version", 1)
            put(
                "records",
                buildJsonArray {
                    for (item in next) {
                        add(
                            buildJsonObject {
                                put("token", item.token)
                                put("processInstance", item.processInstance)
                                put("taskId", item.taskId)
                                put("lifecycle", item.lifecycle)
                                put("startedAt", item.startedAt)
                            },
                        )
                    }
                },
            )
        }
        commit(json.encodeToString(JsonObject.serializer(), payload))
    } catch (_: Exception) {
        false
    }

    private fun publishLocked() {
        val previousInterrupted = records
            .asSequence()
            .filter { it.processInstance != processInstance }
            .map { it.token }
            .toSet()
        if (previousInterrupted != interruptedBatch) {
            interruptedBatch = previousInterrupted
            batchToken = if (previousInterrupted.isEmpty()) null else UUID.randomUUID().toString()
        }
        val state = when {
            corruptToken != null -> State.CORRUPT
            error != null -> State.ERROR
            loaded -> State.READY
            else -> State.LOADING
        }
        statusSnapshot = Status(
            version = 1,
            state = state,
            interruptedCount = interruptedBatch.size,
            batchToken = corruptToken ?: batchToken.takeIf { state == State.READY },
            error = error,
        )
    }

    private fun decode(raw: String): List<Entry> {
        val root = json.parseToJsonElement(raw).jsonObject
        require(root.keys == ROOT_KEYS) { "Unexpected journal keys" }
        val version = (root["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        require(version == 1L) { "Unsupported version" }
        val list = root["records"]?.jsonArray ?: error("Missing records")
        require(list.size <= MAX_RECORDS) { "Too many journal records" }

        val entries = list.map { element ->
            val obj = element as? JsonObject ?: error("Invalid entry")
            require(obj.keys == ENTRY_KEYS) { "Unexpected entry keys" }
            fun canonicalUuid(key: String): String {
                val value = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?: error("Expected string for $key")
                require(UUID.fromString(value).toString() == value) { "Non-canonical UUID for $key" }
                return value
            }
            fun nonNegativeLong(key: String): Long {
                val value = (obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
                    ?: error("Expected long for $key")
                require(value >= 0L) { "Negative number for $key" }
                return value
            }
            Entry(
                token = canonicalUuid("token"),
                processInstance = canonicalUuid("processInstance"),
                taskId = nonNegativeLong("taskId"),
                lifecycle = nonNegativeLong("lifecycle"),
                startedAt = nonNegativeLong("startedAt"),
            )
        }
        require(entries.mapTo(HashSet(entries.size)) { it.token }.size == entries.size) { "Duplicate token" }
        return entries
    }

    companion object {
        private const val MAX_RECORDS = 256
        private val ROOT_KEYS = setOf("version", "records")
        private val ENTRY_KEYS = setOf("token", "processInstance", "taskId", "lifecycle", "startedAt")
        private val PROCESS_INSTANCE = UUID.randomUUID().toString()

        const val INTERRUPTION_MESSAGE =
            "上次手机任务中断或未能保存结束状态，操作结果可能已经发生。本次未执行。请先核对中断提示。"
        const val STORAGE_MESSAGE =
            "无法保存或读取任务状态，本次未执行。请重试保存或读取任务日志。"
    }
}
