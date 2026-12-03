package top.wkbin.taixu.harness

import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 分身任务结构化轨迹记录器（对齐 Twoyi 0.7.5 `trajectories/<epoch ms>.jsonl`）：
 * - 每次 `virtual_screen_task` 运行独立生成一份 `<session>/<epochMs>.jsonl`，并经 `TaiXuDocumentsProvider`
 *   只读暴露在系统文件管理器的 `trajectories/` 目录；
 * - 严格拆分三段耗时：`state_ms`（无障碍树+截图采集）、`llm_ms`（模型推理）、`inject_ms`（手势/文本注入），
 *   配合 `ui_node_count` 与 `frame_sha256` 直接定位「读屏慢 vs 模型慢 vs 点击未生效」；
 * - 所有写入字段均经过脱敏回调，且动作列表仅存结构化摘要（不落明文输入内容）。
 */
class PhoneAgentTrajectoryRecorder(
    private val rootDir: File,
    private val redact: (String) -> String = { it },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class SessionRun internal constructor(
        val file: File,
        private val redact: (String) -> String,
        private val clock: () -> Long,
    ) {
        var totalStateMs: Long = 0L
            private set
        var totalLlmMs: Long = 0L
            private set
        var totalInjectMs: Long = 0L
            private set
        private var lastFrameSha256: String? = null
        var stagnantFrames: Int = 0
            private set

        fun recordStart(session: String, goal: String, packageName: String, modelName: String, modelSource: String) {
            appendLine(
                buildJsonObject {
                    put("type", "start")
                    put("ts", clock())
                    put("session", session)
                    put("goal", redact(goal))
                    put("package", packageName)
                    put("model", modelName)
                    put("model_source", modelSource)
                }.toString(),
            )
        }

        internal fun recordStep(
            step: Int,
            thought: String?,
            memoryAdded: List<String>,
            actions: List<PhoneAgentAction>,
            outcomes: List<String>,
            uiNodeCount: Int,
            stateMs: Long,
            llmMs: Long,
            injectMs: Long,
            frameSha256: String,
        ) {
            totalStateMs += stateMs.coerceAtLeast(0L)
            totalLlmMs += llmMs.coerceAtLeast(0L)
            totalInjectMs += injectMs.coerceAtLeast(0L)
            if (frameSha256 == lastFrameSha256) stagnantFrames++ else stagnantFrames = 0
            lastFrameSha256 = frameSha256

            appendLine(
                buildJsonObject {
                    put("type", "step")
                    put("ts", clock())
                    put("step", step)
                    thought?.takeIf { it.isNotBlank() }?.let { put("thought", redact(it)) }
                    if (memoryAdded.isNotEmpty()) {
                        put("memory_added", JsonArray(memoryAdded.map { JsonPrimitive(redact(it)) }))
                    }
                    put("actions", JsonArray(actions.map { JsonPrimitive(phoneActionLog(it)) }))
                    put("outcomes", JsonArray(outcomes.map { JsonPrimitive(redact(it.take(160))) }))
                    put("ui_node_count", uiNodeCount)
                    put("state_ms", stateMs)
                    put("llm_ms", llmMs)
                    put("inject_ms", injectMs)
                    put("frame_sha256", frameSha256.take(16))
                }.toString(),
            )
        }

        fun recordFinish(success: Boolean, steps: Int, reason: String) {
            appendLine(
                buildJsonObject {
                    put("type", "finish")
                    put("ts", clock())
                    put("success", success)
                    put("steps", steps)
                    put("state_ms_total", totalStateMs)
                    put("llm_ms_total", totalLlmMs)
                    put("inject_ms_total", totalInjectMs)
                    put("stagnant_frames", stagnantFrames)
                    put("reason", redact(reason.take(240)))
                }.toString(),
            )
        }

        fun timingSummary(steps: Int): String =
            "诊断耗时：共 $steps 步 · 感知 ${totalStateMs}ms · 推理 ${totalLlmMs}ms · 注入 ${totalInjectMs}ms"

        private fun appendLine(jsonLine: String) {
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText(jsonLine + "\n", Charsets.UTF_8)
            }
        }
    }

    fun startRun(
        session: String,
        goal: String,
        packageName: String,
        modelName: String,
        modelSource: String,
    ): SessionRun {
        val safeSession = session.replace(Regex("[^A-Za-z0-9_-]"), "_").take(32).ifBlank { "default" }
        val sessionDir = File(rootDir, safeSession)
        val now = clock()
        val file = File(sessionDir, "$now.jsonl")
        pruneOldRuns()
        return SessionRun(file, redact, clock).also {
            it.recordStart(safeSession, goal, packageName, modelName, modelSource)
        }
    }

    private fun pruneOldRuns() {
        runCatching {
            if (!rootDir.exists()) return
            val allFiles = rootDir.walkTopDown()
                .filter { it.isFile && it.extension == "jsonl" }
                .sortedByDescending { it.lastModified() }
                .toList()
            if (allFiles.size >= MAX_RETAINED_FILES) {
                allFiles.drop(MAX_RETAINED_FILES - 1).forEach { it.delete() }
            }
        }
    }

    companion object {
        const val MAX_RETAINED_FILES = 30
    }
}
