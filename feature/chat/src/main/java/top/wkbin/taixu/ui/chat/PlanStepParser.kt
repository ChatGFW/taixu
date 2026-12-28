package top.wkbin.taixu.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** 结构化任务规划的单条步骤展示模型（与文本正则提取的 TaskStepItem 解耦）。 */
data class PlanStepUi(
    val index: Int,
    val title: String,
    val isCompleted: Boolean,
    val isInProgress: Boolean = false,
)

/**
 * plan 工具写入的 stepsJson 防御性解析器。
 *
 * 模型生成的步骤结构不固定：可能是字符串数组、对象数组（title/step/name/description 等
 * 字段名不定，完成状态可能是布尔或 pending/in_progress/completed 枚举字符串）、
 * 字符串化 JSON 数组、也可能被包裹在 {"steps": [...]} 对象里。解析失败一律降级为空列表，绝不让看板崩溃。
 */
object PlanStepParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val TITLE_KEYS = listOf("title", "step", "name", "description", "desc", "task", "content", "action")
    private val STATUS_KEYS = setOf("status", "state", "completed", "isCompleted", "is_completed", "done", "finished")
    private val COMPLETED_STATUSES = setOf(
        "completed", "complete", "done", "finished", "passed", "success", "succeeded", "skipped",
        "已完成", "完成", "已跳过", "✓", "✅",
    )
    private val IN_PROGRESS_STATUSES = setOf(
        "in_progress", "in-progress", "running", "active", "doing", "进行中",
    )

    fun parse(stepsJson: String?): List<PlanStepUi> {
        if (stepsJson.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(stepsJson) }.getOrNull() ?: return emptyList()
        return parseElement(root)
    }

    private fun parseElement(element: JsonElement): List<PlanStepUi> = when (element) {
        is JsonArray -> parseArray(element)
        is JsonObject -> element["steps"]?.let(::parseElement) ?: emptyList()
        is JsonPrimitive -> {
            if (element.isString) {
                val raw = element.contentOrNull?.trim().orEmpty()
                if (raw.startsWith("[") || raw.startsWith("{")) {
                    runCatching { json.parseToJsonElement(raw) }.getOrNull()?.let(::parseElement) ?: emptyList()
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }
    }

    private fun parseArray(array: JsonArray): List<PlanStepUi> {
        val steps = mutableListOf<PlanStepUi>()
        var index = 1
        for (item in array) {
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.takeIf { it.isNotBlank() }?.let { title ->
                    steps.add(PlanStepUi(index++, title.trim(), isCompleted = false))
                }
                is JsonObject -> parseStepObject(item, index)?.let { parsed ->
                    steps.add(parsed)
                    index++
                }
                else -> Unit
            }
        }
        return steps
    }

    private fun parseStepObject(obj: JsonObject, index: Int): PlanStepUi? {
        var title: String? = null
        for (key in TITLE_KEYS) {
            val candidate = obj[key]
            if (candidate is JsonPrimitive) {
                val text = candidate.contentOrNull?.trim()
                if (!text.isNullOrBlank()) {
                    title = text
                    break
                }
            }
        }
        // 字段名完全未知时，取第一个非状态类字符串值兜底。
        if (title == null) {
            for ((key, value) in obj) {
                if (key in STATUS_KEYS) continue
                if (value is JsonPrimitive) {
                    val text = value.contentOrNull?.trim()
                    if (!text.isNullOrBlank()) {
                        title = text
                        break
                    }
                }
            }
        }
        title ?: return null

        var completed = false
        var inProgress = false
        for (key in STATUS_KEYS) {
            val statusValue = obj[key] ?: continue
            if (statusValue !is JsonPrimitive) continue
            val boolVal = statusValue.booleanOrNull
            if (boolVal != null) {
                completed = boolVal
            } else {
                val normalized = statusValue.contentOrNull?.trim()?.lowercase().orEmpty()
                if (normalized in COMPLETED_STATUSES) {
                    completed = true
                } else if (normalized in IN_PROGRESS_STATUSES) {
                    inProgress = true
                }
            }
            if (completed) break
        }
        return PlanStepUi(
            index = index,
            title = title,
            isCompleted = completed,
            isInProgress = !completed && inProgress,
        )
    }

    fun progress(steps: List<PlanStepUi>): Float =
        if (steps.isEmpty()) 0f else steps.count { it.isCompleted }.toFloat() / steps.size
}
