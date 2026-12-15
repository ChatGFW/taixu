package top.wkbin.taixu.runtime.gui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
        val tool: String? = null,
        val action: String? = null,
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
        val latestInterruptedAt: Long? = null,
        val latestTool: String? = null,
        val latestAction: String? = null,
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

    fun createEntry(
        taskId: Long,
        lifecycle: Long,
        tool: String? = null,
        action: String? = null,
    ): Entry =
        Entry(
            token = UUID.randomUUID().toString(),
            processInstance = processInstance,
            taskId = taskId,
            lifecycle = lifecycle,
            startedAt = clock(),
            tool = tool?.trim()?.take(32)?.ifEmpty { null },
            action = sanitizeAction(action),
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

    /** 仅存储读取/写入失败或日志损坏时才阻塞执行；早先进程的中断记录只作提示，不再锁死后续手机操控。 */
    fun refusal(): String? = synchronized(lock) {
        if (!loadLocked() || error != null) STORAGE_MESSAGE else null
    }

    /** 早先进程遗留的未结束任务提醒（不阻塞新任务；可在 设置 → 手机操作模型 确认清除）。 */
    fun interruptionNotice(): String? = synchronized(lock) {
        if (!loadLocked() || interruptedBatch.isEmpty()) return@synchronized null
        val snap = statusSnapshot
        val detail = buildList {
            snap.latestInterruptedAt?.let { ts ->
                add("时间 ${SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))}")
            }
            snap.latestTool?.let { add("工具 $it") }
            snap.latestAction?.let { add("动作 $it") }
        }.joinToString(" · ")
        if (detail.isEmpty()) {
            "上次手机任务（共 ${snap.interruptedCount} 条）在应用退出前未及保存结束状态；不影响新任务，可在「我已核对」后清除提示。"
        } else {
            "上次手机任务中断（共 ${snap.interruptedCount} 条，$detail）；不影响新任务。"
        }
    }

    fun mark(entry: Entry): Boolean = synchronized(lock) {
        if (!loadLocked() || error != null) return false
        if (records.any { it.token == entry.token }) return true
        val base = if (records.size >= MAX_RECORDS) {
            val staleOld = records.firstOrNull { it.processInstance != processInstance }
            if (staleOld != null) {
                records.filterNot { it.token == staleOld.token }
            } else {
                error = "writeFailed"
                publishLocked()
                return false
            }
        } else {
            records
        }
        writeLocked(base + entry)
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
                                item.tool?.let { put("tool", it) }
                                item.action?.let { put("action", it) }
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
        val priorEntries = records.filter { it.processInstance != processInstance }
        val previousInterrupted = priorEntries.mapTo(mutableSetOf()) { it.token }
        if (previousInterrupted != interruptedBatch) {
            interruptedBatch = previousInterrupted
            batchToken = if (previousInterrupted.isEmpty()) null else UUID.randomUUID().toString()
        }
        val latestPrior = priorEntries.maxByOrNull { it.startedAt }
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
            latestInterruptedAt = latestPrior?.startedAt,
            latestTool = latestPrior?.tool,
            latestAction = latestPrior?.action,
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
            require(obj.keys.containsAll(ENTRY_KEYS) && OPTIONAL_ENTRY_KEYS.containsAll(obj.keys - ENTRY_KEYS)) {
                "Unexpected entry keys"
            }
            fun optionalText(key: String): String? {
                val el = obj[key] ?: return null
                return (el as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?: error("Expected string for $key")
            }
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
                tool = optionalText("tool"),
                action = optionalText("action"),
            )
        }
        require(entries.mapTo(HashSet(entries.size)) { it.token }.size == entries.size) { "Duplicate token" }
        return entries
    }

    companion object {
        private const val MAX_RECORDS = 256
        private val ROOT_KEYS = setOf("version", "records")
        private val ENTRY_KEYS = setOf("token", "processInstance", "taskId", "lifecycle", "startedAt")
        private val OPTIONAL_ENTRY_KEYS = setOf("tool", "action")
        private val PROCESS_INSTANCE = UUID.randomUUID().toString()
        private val QUOTED_SEGMENT = Regex(""""[^"]*"|'[^']*'""")
        private val URL_WITH_PATH = Regex("""(https?://[^/\s?#]+)\S*""", RegexOption.IGNORE_CASE)

        fun sanitizeAction(raw: String?): String? {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return null
            val maskedQuotes = QUOTED_SEGMENT.replace(cleaned, "[...]")
            val hostOnlyUrl = URL_WITH_PATH.replace(maskedQuotes) { it.groupValues[1] }
            return hostOnlyUrl.replace(Regex("\\s+"), " ").trim().take(64).ifEmpty { null }
        }

        const val INTERRUPTION_MESSAGE =
            "上次手机任务中断或未能保存结束状态；不影响新任务，可在 设置 → 手机操作模型 确认清除。"
        const val STORAGE_MESSAGE =
            "无法保存或读取手机任务状态，本次未执行。请前往 设置 → 手机操作模型 重试恢复。"
    }
}
