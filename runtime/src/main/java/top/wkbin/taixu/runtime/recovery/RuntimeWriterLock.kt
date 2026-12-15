package top.wkbin.taixu.runtime.recovery

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import top.wkbin.taixu.runtime.proot.ProcFsProcessReader
import top.wkbin.taixu.runtime.proot.ProotProcessOwnership
import top.wkbin.taixu.runtime.proot.ProotProcessReader

/**
 * 抗 PID 复用与旧格式兼容的运行时写入锁（净室移植自 dsh-Go `#3641` / `#3647`）：
 * - 新格式记录 `version=2` + `pid` + `startTimeTicks`（来自 `/proc/<pid>/stat`）+ `ownerToken`；
 * - 若设备重启后 PID 被别的进程复用（`actualStartTicks != record.startTimeTicks`），立即判定旧锁过期并接管；
 * - 若遗留旧格式纯 PID 文件（如 `"12345"`），检查存活与超时阈值后平滑接管。
 */
internal class RuntimeWriterLock(
    private val reader: ProotProcessReader = ProcFsProcessReader,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class TakeoverReason {
        PID_GONE,
        PID_REUSED,
        LEGACY_EXPIRED,
        CORRUPT,
    }

    data class Lease(
        val lockFile: File,
        val token: String,
    ) {
        fun release(): Boolean {
            if (!lockFile.isFile) return true
            val raw = runCatching { lockFile.readText(Charsets.UTF_8) }.getOrNull() ?: return false
            val currentToken = runCatching {
                val obj = Json.parseToJsonElement(raw).jsonObject
                (obj["token"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            }.getOrNull()
            return if (currentToken == token) runCatching { lockFile.delete() }.getOrDefault(false) else false
        }
    }

    sealed interface AcquireResult {
        data class Acquired(val lease: Lease, val tookOver: TakeoverReason? = null) : AcquireResult
        data class Busy(val holderPid: Int) : AcquireResult
    }

    private data class ExistingEvaluation(
        val busyPid: Int? = null,
        val takeover: TakeoverReason? = null,
    )

    fun tryAcquire(
        lockFile: File,
        currentPid: Int,
        currentStartTicks: String,
        legacyStaleAfterMs: Long = DEFAULT_LEGACY_STALE_MS,
    ): AcquireResult {
        val tookOver: TakeoverReason? = if (lockFile.exists()) {
            val eval = evaluateExisting(lockFile, legacyStaleAfterMs)
            if (eval.busyPid != null) return AcquireResult.Busy(eval.busyPid)
            eval.takeover
        } else {
            null
        }

        val token = UUID.randomUUID().toString()
        val payload = buildJsonObject {
            put("version", 2)
            put("pid", currentPid)
            put("startTimeTicks", currentStartTicks)
            put("acquiredAtMs", clock())
            put("token", token)
        }
        writeAtomic(lockFile, Json.encodeToString(JsonObject.serializer(), payload))
        return AcquireResult.Acquired(lease = Lease(lockFile, token), tookOver = tookOver)
    }

    private fun evaluateExisting(lockFile: File, legacyStaleAfterMs: Long): ExistingEvaluation {
        val raw = runCatching { lockFile.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
        if (raw.isEmpty()) return ExistingEvaluation(takeover = TakeoverReason.CORRUPT)

        val legacyPid = raw.toIntOrNull()
        if (legacyPid != null && legacyPid > 0) {
            return if (!isPidAlive(legacyPid)) {
                ExistingEvaluation(takeover = TakeoverReason.PID_GONE)
            } else if (clock() - lockFile.lastModified() >= legacyStaleAfterMs) {
                ExistingEvaluation(takeover = TakeoverReason.LEGACY_EXPIRED)
            } else {
                ExistingEvaluation(busyPid = legacyPid)
            }
        }

        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return ExistingEvaluation(takeover = TakeoverReason.CORRUPT)
        val version = (obj["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        val holderPid = (obj["pid"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val holderTicks = (obj["startTimeTicks"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (version != 2L || holderPid == null || holderPid <= 0 || holderTicks.isNullOrBlank()) {
            return ExistingEvaluation(takeover = TakeoverReason.CORRUPT)
        }

        val statText = runCatching { reader.stat(holderPid) }.getOrNull()
            ?: return ExistingEvaluation(takeover = TakeoverReason.PID_GONE)
        val stateChar = statText.substringAfterLast(") ", "").firstOrNull()
        if (stateChar == 'Z' || stateChar == 'X') {
            return ExistingEvaluation(takeover = TakeoverReason.PID_GONE)
        }
        val parsed = ProotProcessOwnership.parseStat(statText)
            ?: return ExistingEvaluation(takeover = TakeoverReason.CORRUPT)
        return if (parsed.second != holderTicks) {
            ExistingEvaluation(takeover = TakeoverReason.PID_REUSED)
        } else {
            ExistingEvaluation(busyPid = holderPid)
        }
    }

    private fun isPidAlive(pid: Int): Boolean {
        val statText = runCatching { reader.stat(pid) }.getOrNull() ?: return false
        val stateChar = statText.substringAfterLast(") ", "").firstOrNull()
        return stateChar != 'Z' && stateChar != 'X'
    }

    private fun writeAtomic(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val DEFAULT_LEGACY_STALE_MS = 15_000L
    }
}
