package top.wkbin.taixu.runtime

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import top.wkbin.taixu.runtime.diagnostics.DiagnosticsEvidenceStore
import top.wkbin.taixu.runtime.diagnostics.EvidenceKind

data class SafeModeSnapshot(
    val state: SafeModeState = SafeModeState.OFF,
    val strikes: Int = 0,
    val lastKind: SandboxFailureKind? = null,
    val lastExitCode: Int? = null,
    val lastSummary: String? = null,
    val notice: String? = null,
    val restartTimestamps: List<Long> = emptyList(),
)

/**
 * 沙箱故障分类与 SafeMode 状态追踪器。
 *
 * 将 [RuntimeCrashClassifier] 与 [RuntimeSafeModePolicy] 的纯策略接入运行时生命周期，
 * 并将状态快照原子持久化到 `metadata/safe-mode.json`，供后台守护与设置界面观测或解除救援模式。
 */
class RuntimeSafeModeTracker(
    private val stateFile: File? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _snapshot = MutableStateFlow(loadInitial())
    val snapshot: StateFlow<SafeModeSnapshot> = _snapshot.asStateFlow()
    @Volatile private var evidenceStore: DiagnosticsEvidenceStore? = null

    fun attachEvidenceStore(store: DiagnosticsEvidenceStore) {
        evidenceStore = store
    }

    @Synchronized
    fun onProcessExited(
        exitCode: Int,
        outputTail: String,
        upMs: Long? = null,
        ready: Boolean = upMs != null,
        nowMs: Long = System.currentTimeMillis(),
    ): SandboxCrashReport {
        val current = _snapshot.value
        val report = RuntimeCrashClassifier.classify(
            exitCode = exitCode,
            outputTail = outputTail,
            upMs = upMs,
            ready = ready,
            safeMode = current.state == SafeModeState.ON,
        )
        if (exitCode == 0) {
            markHealthyElapsedLocked(upMs ?: 0L)
            return report
        }
        val transition = RuntimeSafeModePolicy.onFailure(
            currentState = current.state,
            currentStrikes = current.strikes,
            report = report,
        )
        val updated = current.copy(
            state = transition.nextState,
            strikes = transition.nextStrikes,
            lastKind = report.kind,
            lastExitCode = report.exitCode,
            lastSummary = report.summary,
            notice = transition.notice ?: current.notice,
            restartTimestamps = current.restartTimestamps.filter { nowMs - it < RuntimeSafeModePolicy.RESTART_WINDOW_MS },
        )
        persist(updated)
        emitStageEvidence(
            stage = if (transition.restartInSafeMode) "recovering" else "failed",
            code = exitCode,
            atMs = nowMs,
        )
        return report
    }

    @Synchronized
    fun nextAutoRestartDelayMs(
        report: SandboxCrashReport,
        upMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? {
        val current = _snapshot.value
        val pruned = current.restartTimestamps.filter { nowMs - it < RuntimeSafeModePolicy.RESTART_WINDOW_MS }
        val delay = RuntimeSafeModePolicy.autoRestartDelayMs(
            kind = report.kind,
            exitCode = report.exitCode,
            upMs = upMs,
            recentRestartTimestamps = pruned,
            nowMs = nowMs,
        ) ?: return null
        persist(current.copy(restartTimestamps = pruned + nowMs))
        return delay
    }

    @Synchronized
    fun tryExitSafeMode(): SafeModeSnapshot {
        val current = _snapshot.value
        val next = RuntimeSafeModePolicy.onStartRequest(current.state, requestSafeMode = false)
        if (next == SafeModeState.PROBATION) emitStageEvidence("recovering")
        return persist(
            current.copy(
                state = next,
                notice = if (next == SafeModeState.PROBATION) {
                    "已切入正常模式观察期（连续稳定运行 120 秒后解除）"
                } else {
                    current.notice
                },
            ),
        )
    }

    @Synchronized
    fun enterSafeMode(reason: String = "已手动启用沙箱救援模式"): SafeModeSnapshot {
        emitStageEvidence("recovering")
        return persist(_snapshot.value.copy(state = SafeModeState.ON, notice = reason))
    }

    @Synchronized
    fun reset(): SafeModeSnapshot = persist(SafeModeSnapshot())

    @Synchronized
    fun onHealthyElapsed(upMs: Long): SafeModeSnapshot = markHealthyElapsedLocked(upMs)

    private fun markHealthyElapsedLocked(upMs: Long): SafeModeSnapshot {
        val current = _snapshot.value
        val next = RuntimeSafeModePolicy.onHealthyElapsed(current.state, upMs)
        if (next == current.state) return current
        emitStageEvidence("running", code = 0)
        return persist(current.copy(state = next, strikes = 0, notice = null))
    }

    private fun emitStageEvidence(
        stage: String,
        code: Int? = null,
        atMs: Long = System.currentTimeMillis(),
    ) {
        val store = evidenceStore ?: return
        runCatching {
            val fields = buildMap<String, Any?> {
                put("stage", stage)
                put("backend", "proot")
                if (code != null) put("code", code)
            }
            store.append(EvidenceKind.RUNTIME_STAGES, fields, at = atMs)
        }
    }

    private fun loadInitial(): SafeModeSnapshot {
        val file = stateFile ?: return SafeModeSnapshot()
        if (!file.isFile) return SafeModeSnapshot()
        return runCatching {
            val obj = json.parseToJsonElement(file.readText()).jsonObject
            val state = obj["state"]?.jsonPrimitive?.contentOrNull
                ?.let { wire -> SafeModeState.entries.firstOrNull { it.wire == wire || it.name == wire } }
                ?: SafeModeState.OFF
            val lastKind = obj["lastKind"]?.jsonPrimitive?.contentOrNull
                ?.let { wire -> SandboxFailureKind.entries.firstOrNull { it.wire == wire || it.name == wire } }
            val timestamps = (obj["restartTimestamps"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.longOrNull }
                .orEmpty()
            SafeModeSnapshot(
                state = state,
                strikes = obj["strikes"]?.jsonPrimitive?.intOrNull ?: 0,
                lastKind = lastKind,
                lastExitCode = obj["lastExitCode"]?.jsonPrimitive?.intOrNull,
                lastSummary = obj["lastSummary"]?.jsonPrimitive?.contentOrNull,
                notice = obj["notice"]?.jsonPrimitive?.contentOrNull,
                restartTimestamps = timestamps,
            )
        }.getOrDefault(SafeModeSnapshot())
    }

    private fun persist(snapshot: SafeModeSnapshot): SafeModeSnapshot {
        _snapshot.value = snapshot
        val file = stateFile ?: return snapshot
        runCatching {
            file.parentFile?.mkdirs()
            val obj = buildJsonObject {
                put("state", snapshot.state.wire)
                put("strikes", snapshot.strikes)
                snapshot.lastKind?.let { put("lastKind", it.wire) }
                snapshot.lastExitCode?.let { put("lastExitCode", it) }
                snapshot.lastSummary?.let { put("lastSummary", it) }
                snapshot.notice?.let { put("notice", it) }
                put("restartTimestamps", JsonArray(snapshot.restartTimestamps.map(::JsonPrimitive)))
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), obj))
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
        return snapshot
    }
}
