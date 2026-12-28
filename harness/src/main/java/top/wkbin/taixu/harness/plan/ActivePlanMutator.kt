package top.wkbin.taixu.harness.plan

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

data class PlanStepRecord(
    val id: String,
    val title: String,
    val status: String,
)

data class PlanProgressSummary(
    val total: Int,
    val completed: Int,
    val steps: List<PlanStepRecord>,
    val nextIncomplete: PlanStepRecord?,
)

/**
 * Pure Kotlin helper for normalizing, summarizing, and advancing persisted plan steps.
 */
object ActivePlanMutator {
    private val json = Json { ignoreUnknownKeys = true }
    private val TITLE_KEYS = listOf("title", "step", "name", "description", "desc", "task", "content", "action")
    private val STATUS_KEYS = setOf("status", "state", "completed", "isCompleted", "is_completed", "done", "finished")
    private val ID_KEYS = listOf("id", "step_id", "stepId", "index")

    val COMPLETED_STATUSES = setOf(
        "completed", "complete", "done", "finished", "passed", "success", "succeeded", "skipped",
        "已完成", "完成", "已跳过", "✓", "✅",
    )
    val IN_PROGRESS_STATUSES = setOf(
        "in_progress", "in-progress", "running", "active", "doing", "进行中",
    )

    fun isCompletedStatus(status: String): Boolean = status.trim().lowercase() in COMPLETED_STATUSES

    fun isInProgressStatus(status: String): Boolean = status.trim().lowercase() in IN_PROGRESS_STATUSES

    fun normalizeStepsElement(element: JsonElement?): JsonElement? {
        if (element is JsonPrimitive && element.isString) {
            val raw = element.contentOrNull?.trim().orEmpty()
            if (raw.startsWith("[") || raw.startsWith("{")) {
                return runCatching { json.parseToJsonElement(raw) }.getOrDefault(element)
            }
        }
        return element
    }

    fun normalizeStepsJson(element: JsonElement?): String =
        normalizeStepsElement(element)?.toString() ?: "[]"

    fun parseSteps(stepsJson: String?): List<PlanStepRecord> {
        if (stepsJson.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(stepsJson) }.getOrNull() ?: return emptyList()
        return parseElement(root)
    }

    private fun parseElement(element: JsonElement): List<PlanStepRecord> = when (element) {
        is JsonArray -> parseArray(element)
        is JsonObject -> element["steps"]?.let(::parseElement) ?: emptyList()
        is JsonPrimitive -> {
            val unwrapped = normalizeStepsElement(element)
            if (unwrapped !== element && unwrapped != null) parseElement(unwrapped) else emptyList()
        }
    }

    private fun parseArray(array: JsonArray): List<PlanStepRecord> {
        val steps = mutableListOf<PlanStepRecord>()
        var index = 1
        for (item in array) {
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let { title ->
                    steps += PlanStepRecord(id = index.toString(), title = title, status = "pending")
                    index++
                }
                is JsonObject -> parseStepObject(item, index)?.let { record ->
                    steps += record
                    index++
                }
                else -> Unit
            }
        }
        return steps
    }

    private fun parseStepObject(obj: JsonObject, index: Int): PlanStepRecord? {
        var title: String? = null
        for (key in TITLE_KEYS) {
            val text = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!text.isNullOrBlank()) {
                title = text
                break
            }
        }
        if (title == null) {
            for ((key, value) in obj) {
                if (key in STATUS_KEYS || key in ID_KEYS) continue
                val text = (value as? JsonPrimitive)?.contentOrNull?.trim()
                if (!text.isNullOrBlank()) {
                    title = text
                    break
                }
            }
        }
        title ?: return null

        val explicitId = extractExplicitId(obj) ?: index.toString()
        val status = extractStatus(obj)
        return PlanStepRecord(id = explicitId, title = title, status = status)
    }

    private fun extractExplicitId(obj: JsonObject): String? {
        for (key in ID_KEYS) {
            val raw = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!raw.isNullOrBlank()) return raw
        }
        return null
    }

    private fun extractStatus(obj: JsonObject): String {
        for (key in STATUS_KEYS) {
            val value = obj[key] as? JsonPrimitive ?: continue
            val boolVal = value.booleanOrNull
            if (boolVal != null) {
                if (boolVal) return "completed"
                continue
            }
            val text = value.contentOrNull?.trim().orEmpty()
            if (text.isNotEmpty()) {
                return when {
                    isCompletedStatus(text) -> "completed"
                    isInProgressStatus(text) -> "in_progress"
                    else -> text
                }
            }
        }
        return "pending"
    }

    fun summarize(stepsJson: String?): PlanProgressSummary {
        val steps = parseSteps(stepsJson)
        val completed = steps.count { isCompletedStatus(it.status) }
        val next = steps.firstOrNull { !isCompletedStatus(it.status) && isInProgressStatus(it.status) }
            ?: steps.firstOrNull { !isCompletedStatus(it.status) }
        return PlanProgressSummary(
            total = steps.size,
            completed = completed,
            steps = steps,
            nextIncomplete = next,
        )
    }

    fun hasIncompleteSteps(stepsJson: String?): Boolean {
        val summary = summarize(stepsJson)
        return summary.total > 0 && summary.completed < summary.total
    }

    fun encodeSteps(steps: List<PlanStepRecord>): String = buildJsonArray {
        steps.forEach { step ->
            add(
                buildJsonObject {
                    put("id", step.id)
                    put("title", step.title)
                    put("status", step.status)
                },
            )
        }
    }.toString()

    fun markAllCompleted(stepsJson: String): String {
        val steps = parseSteps(stepsJson)
        if (steps.isEmpty()) return stepsJson
        return encodeSteps(
            steps.map { step ->
                if (isCompletedStatus(step.status)) step else step.copy(status = "completed")
            },
        )
    }

    fun advance(currentStepsJson: String, args: JsonObject, requestedStatus: String?): String {
        val stepsElement = normalizeStepsElement(args["steps"])
        if (stepsElement != null) {
            val existing = parseSteps(currentStepsJson)
            val incoming = parseSteps(stepsElement.toString())
            if (existing.isNotEmpty() && incoming.isNotEmpty() && incoming.size < existing.size) {
                val incomingIds = extractIncomingIds(stepsElement)
                val allMatchExisting = incoming.indices.all { idx ->
                    val candidateId = incomingIds.getOrNull(idx) ?: incoming[idx].id
                    findStepIndex(existing, candidateId) >= 0
                }
                if (allMatchExisting) {
                    val merged = existing.toMutableList()
                    incoming.forEachIndexed { idx, patch ->
                        val candidateId = incomingIds.getOrNull(idx) ?: patch.id
                        val targetIdx = findStepIndex(merged, candidateId)
                        if (targetIdx >= 0) {
                            val current = merged[targetIdx]
                            merged[targetIdx] = current.copy(
                                title = patch.title.ifBlank { current.title },
                                status = patch.status,
                            )
                        }
                    }
                    return encodeSteps(promoteNextIfNoneInProgress(merged))
                }
            }
            return stepsElement.toString()
        }

        val targets = collectTargetIdentifiers(args)
        if (targets.isNotEmpty()) {
            val existing = parseSteps(currentStepsJson)
            if (existing.isEmpty()) return currentStepsJson
            val updated = existing.mapIndexed { idx, step ->
                val indexStr = (idx + 1).toString()
                val matched = step.id in targets || indexStr in targets || step.title.trim() in targets
                if (matched) step.copy(status = "completed") else step
            }
            return encodeSteps(promoteNextIfNoneInProgress(updated))
        }

        return when (requestedStatus) {
            "completed" -> markAllCompleted(currentStepsJson)
            "cancelled" -> currentStepsJson
            else -> advanceSingleActiveStep(currentStepsJson)
        }
    }

    private fun extractIncomingIds(element: JsonElement): List<String?> {
        val array = when (element) {
            is JsonArray -> element
            is JsonObject -> element["steps"] as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return array.map { item -> (item as? JsonObject)?.let(::extractExplicitId) }
    }

    private fun findStepIndex(steps: List<PlanStepRecord>, identifier: String): Int {
        val trimmed = identifier.trim()
        val byId = steps.indexOfFirst { it.id == trimmed }
        if (byId >= 0) return byId
        val numeric = trimmed.toIntOrNull()
        if (numeric != null && numeric in 1..steps.size) return numeric - 1
        return -1
    }

    private fun collectTargetIdentifiers(args: JsonObject): Set<String> {
        val result = linkedSetOf<String>()
        for (key in listOf("step_id", "stepId", "id")) {
            val value = (args[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!value.isNullOrBlank()) result += value
        }
        for (key in listOf("completed_steps", "completedSteps")) {
            when (val elem = args[key]) {
                is JsonArray -> elem.forEach { item ->
                    (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let { result += it }
                }
                is JsonPrimitive -> elem.contentOrNull?.split(",", "，", ";", "；")?.forEach { part ->
                    part.trim().takeIf { it.isNotBlank() }?.let { result += it }
                }
                else -> Unit
            }
        }
        return result
    }

    private fun advanceSingleActiveStep(currentStepsJson: String): String {
        val existing = parseSteps(currentStepsJson)
        if (existing.isEmpty()) return currentStepsJson
        val activeIdx = existing.indexOfFirst { !isCompletedStatus(it.status) && isInProgressStatus(it.status) }
            .takeIf { it >= 0 }
            ?: existing.indexOfFirst { !isCompletedStatus(it.status) }
        if (activeIdx < 0) return currentStepsJson
        val updated = existing.toMutableList()
        updated[activeIdx] = updated[activeIdx].copy(status = "completed")
        val nextIdx = ((activeIdx + 1) until updated.size).firstOrNull { !isCompletedStatus(updated[it].status) }
            ?: updated.indexOfFirst { !isCompletedStatus(it.status) }
        if (nextIdx >= 0) {
            updated[nextIdx] = updated[nextIdx].copy(status = "in_progress")
        }
        return encodeSteps(updated)
    }

    private fun promoteNextIfNoneInProgress(steps: List<PlanStepRecord>): List<PlanStepRecord> {
        if (steps.any { !isCompletedStatus(it.status) && isInProgressStatus(it.status) }) return steps
        val nextIdx = steps.indexOfFirst { !isCompletedStatus(it.status) }
        if (nextIdx < 0) return steps
        val copy = steps.toMutableList()
        copy[nextIdx] = copy[nextIdx].copy(status = "in_progress")
        return copy
    }
}
