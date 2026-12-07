package top.wkbin.taixu.harness.dual

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 模型无关的 Planner 决策协议解析器（Model-Agnostic Protocol Parser）。
 *
 * 核心目标：
 * 太墟支持任何 LLM（OpenAI, Anthropic Claude, Google Gemini, DeepSeek, 阿里通义千问, 智谱 GLM, 本地 Ollama 等）。
 * 本解析器专为多模型输出设计，具备高度容错：
 * 1. 优先提取 Markdown 代码块 ```json ... ```；
 * 2. 兜底提取前后带有杂质文本的裸 JSON 对象 `{ ... }`；
 * 3. 对小参数量或未严格遵循 JSON 的自然语言回复，支持中英文完成信号智能识别；
 * 4. 支持多步骤 DAG 依赖拆解（INIT_PLAN / REPLAN / EXECUTE_STEP）；
 * 5. 彻底解耦，不依赖特定厂商私有结构。
 */
object PlannerProtocolParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 决策协议的已知顶层字段；裸 JSON 兜底提取需命中其一才被接受为决策对象。 */
    private val KNOWN_DECISION_KEYS = setOf("thought", "action", "plan", "steps", "step", "finalReport")
    private val FENCE_START = Regex("""```(?:json)?\s*\{""", RegexOption.IGNORE_CASE)
    private val ZH_NEGATIONS = listOf("未完成", "尚未", "没有完成", "还未", "未能", "无法完成", "没完成", "并未", "并非")
    private val EN_NEGATION_PATTERN = Regex(
        """\b(not\s+(?:yet\s+)?(?:all\s+)?(?:tasks\s+are\s+)?(?:completed|finished|done)|never\s+(?:completed|finished)|incomplete|unfinished|unable\s+to\s+complete|could\s+not\s+complete)\b""",
        RegexOption.IGNORE_CASE,
    )

    internal data class ParsedPlannerDecision(
        val decision: PlannerDecision,
        val isNaturalLanguageFallback: Boolean,
    )

    fun parse(text: String, currentSteps: List<PlanStep>): PlannerDecision =
        parseDetailed(text, currentSteps).decision

    internal fun parseDetailed(text: String, currentSteps: List<PlanStep>): ParsedPlannerDecision {
        val parsed = extractProtocolJson(text)

        if (parsed == null) {
            return if (isNaturalLanguageCompleted(text)) {
                ParsedPlannerDecision(
                    decision = PlannerDecision.Finish(finalReport = text, completedSteps = currentSteps),
                    isNaturalLanguageFallback = true,
                )
            } else {
                // 兜底 id 避开既有步骤 id：撞 id 时协调器会按旧状态保留而静默丢弃新指令
                val step = PlanStep(
                    id = nextFallbackStepId(currentSteps),
                    title = "执行下一步",
                    instruction = text.take(500),
                )
                ParsedPlannerDecision(
                    decision = PlannerDecision.ExecuteStep(step = step, updatedPlan = currentSteps + step),
                    isNaturalLanguageFallback = true,
                )
            }
        }

        val thought = parsed["thought"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val action = parsed["action"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: run {
            if (parsed["plan"] != null || parsed["steps"] != null) "INIT_PLAN" else "EXECUTE_STEP"
        }

        val structured = when (action) {
            "FINISH" -> {
                val report = parsed["finalReport"]?.jsonPrimitive?.contentOrNull ?: text
                PlannerDecision.Finish(finalReport = report, completedSteps = currentSteps)
            }
            "REPLAN" -> {
                val reason = if (thought.isNotBlank()) thought else "规划方案微调"
                val planList = parsePlanArray(parsed) ?: currentSteps
                PlannerDecision.Replan(reason = reason, newSteps = planList)
            }
            "INIT_PLAN" -> {
                val planList = parsePlanArray(parsed)
                if (!planList.isNullOrEmpty()) {
                    PlannerDecision.InitializePlan(thought = thought, plan = planList)
                } else {
                    val stepObj = parsed["step"] as? JsonObject
                    if (stepObj != null) {
                        val step = parseStepObject(stepObj, defaultId = "step_1", defaultInstruction = thought)
                        PlannerDecision.ExecuteStep(step = step, updatedPlan = currentSteps + step)
                    } else {
                        PlannerDecision.InitializePlan(thought = thought, plan = currentSteps)
                    }
                }
            }
            else -> {
                val planList = parsePlanArray(parsed)
                if (!planList.isNullOrEmpty() && currentSteps.isEmpty()) {
                    PlannerDecision.InitializePlan(thought = thought, plan = planList)
                } else {
                    val stepObj = parsed["step"] as? JsonObject
                    val fallbackId = nextFallbackStepId(currentSteps)
                    val step = if (stepObj != null) {
                        parseStepObject(stepObj, defaultId = fallbackId, defaultInstruction = thought.ifBlank { text })
                    } else {
                        PlanStep(
                            id = fallbackId,
                            title = "工序 $fallbackId",
                            instruction = thought.ifBlank { text },
                        )
                    }
                    PlannerDecision.ExecuteStep(step = step, updatedPlan = currentSteps + step)
                }
            }
        }
        return ParsedPlannerDecision(decision = structured, isNaturalLanguageFallback = false)
    }

    private fun extractProtocolJson(text: String): JsonObject? {
        for (match in FENCE_START.findAll(text)) {
            val braceStart = match.range.last
            val candidate = extractBalancedObject(text, braceStart) ?: continue
            val obj = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            if (obj != null) return obj
        }
        var index = text.indexOf('{')
        while (index >= 0) {
            val candidate = extractBalancedObject(text, index)
            if (candidate != null) {
                val obj = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
                if (obj != null && obj.keys.any { it in KNOWN_DECISION_KEYS }) return obj
                index = text.indexOf('{', index + candidate.length)
            } else {
                index = text.indexOf('{', index + 1)
            }
        }
        return null
    }

    private fun extractBalancedObject(text: String, startIndex: Int): String? {
        if (startIndex !in text.indices || text[startIndex] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in startIndex until text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(startIndex, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun isNaturalLanguageCompleted(text: String): Boolean {
        if (ZH_NEGATIONS.any { it in text } || EN_NEGATION_PATTERN.containsMatchIn(text)) return false
        val zhMatched = listOf("已完成", "全部完成", "实现完毕", "任务完成").any { token ->
            var pos = text.indexOf(token)
            var positive = false
            while (pos >= 0) {
                val prev = if (pos > 0) text[pos - 1] else ' '
                if (prev !in setOf('未', '没', '不', '非')) {
                    positive = true
                    break
                }
                pos = text.indexOf(token, pos + token.length)
            }
            positive
        }
        if (zhMatched) return true
        val lower = text.lowercase()
        return listOf("completed", "all done", "finished", "all tasks are completed")
            .any { Regex("(^|[^a-z])${Regex.escape(it)}([^a-z]|$)").containsMatchIn(lower) }
    }

    /** 生成不与既有步骤冲突的兜底步骤 id（step_N 递增直到不撞车）。 */
    private fun nextFallbackStepId(currentSteps: List<PlanStep>): String {
        val existing = currentSteps.mapTo(hashSetOf()) { it.id }
        var n = currentSteps.size + 1
        while ("step_$n" in existing) n++
        return "step_$n"
    }

    private fun parsePlanArray(parsed: JsonObject): List<PlanStep>? {
        val array = (parsed["plan"] as? JsonArray) ?: (parsed["steps"] as? JsonArray) ?: return null
        return array.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            parseStepObject(obj, defaultId = "step_${index + 1}", defaultInstruction = "")
        }
    }

    private fun parseStepObject(stepObj: JsonObject, defaultId: String, defaultInstruction: String): PlanStep {
        val stepId = stepObj["id"]?.jsonPrimitive?.contentOrNull ?: defaultId
        val title = stepObj["title"]?.jsonPrimitive?.contentOrNull ?: "工序 $stepId"
        val instruction = stepObj["instruction"]?.jsonPrimitive?.contentOrNull ?: defaultInstruction
        val expected = stepObj["expectedOutcome"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val dependencies = runCatching {
            stepObj["dependencies"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
        }.getOrNull().orEmpty()

        return PlanStep(
            id = stepId,
            title = title,
            instruction = instruction,
            expectedOutcome = expected,
            dependencies = dependencies,
        )
    }
}
