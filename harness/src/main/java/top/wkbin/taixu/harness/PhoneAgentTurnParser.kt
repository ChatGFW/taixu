package top.wkbin.taixu.harness

import top.wkbin.taixu.harness.plan.PhonePlan
import top.wkbin.taixu.harness.plan.PhonePlanParser

/**
 * 分身操作模型单轮解析与三振熔断纠偏（对齐 Twoyi 0.7.5 `fast_agent` 并扩展 `<plan>` 多步条件计划）：
 * 1. `<add_memory>...</add_memory>` 伴随记忆：写在 `<answer>` / `<plan>` 之外，与同轮操作一并提交，零额外轮次开销；
 * 2. 同屏表单确定性批处理：当同一弹窗/表单内目标可见且不引发切页时，允许 `<answer>` 内顺序写最多 3 条
 *    `Tap` / `Type` / `Type_Secret`（如点焦点 -> 填账号 -> 填密码 / 点提交），切页类动作禁止拼批；
 * 3. 多步条件微计划：`<plan>` 内允许最多 8 步含 `WaitFor` / `Assert` / `DismissPopup` 的顺序微计划；
 * 4. 畸形输出三振熔断：识别全角标点、JSON/XML 工具格式漂移、`<add_memory>` 误入 `<answer>` 等，
 *    前两次给出精准 ASCII 纠偏提示，连续 3 次畸形立即熔断停止，防止无限重试烧 Token。
 */
internal data class PhoneAgentTurn(
    val actions: List<PhoneAgentAction>,
    val addedMemory: List<String> = emptyList(),
    val thought: String? = null,
    val plan: PhonePlan? = null,
)

internal object PhoneAgentTurnParser {
    const val MAX_BATCH_ACTIONS = 3
    const val MAX_INVALID_STRIKES = 3
    private const val MAX_MEMORY_ITEM_CHARS = 240

    private val MEMORY_TAG_REGEX = Regex("<add_memory>([\\s\\S]*?)</add_memory>")
    private val THINK_TAG_REGEX = Regex("(?s)<think>(.*?)</think>")
    private val PLAN_TAG_REGEX = Regex("<plan>([\\s\\S]*?)</plan>")

    fun parse(raw: String): PhoneAgentTurn? {
        if (raw.length > 32_768) return null
        val thought = THINK_TAG_REGEX.find(raw)?.groupValues?.get(1)
            ?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotBlank() }
            ?.take(60)

        if (PhonePlanParser.containsPlanTag(raw)) {
            if (raw.contains("<answer>") || raw.contains("</answer>")) return null
            val plan = PhonePlanParser.parse(raw) ?: return null
            val outsidePlan = PLAN_TAG_REGEX.replace(raw, "")
            val memories = extractMemories(outsidePlan)
            return PhoneAgentTurn(
                actions = emptyList(),
                addedMemory = memories,
                thought = thought,
                plan = plan,
            )
        }

        val answerCheck = Regex("<answer>([\\s\\S]*?)</answer>").findAll(raw).toList()
        if (answerCheck.size == 1 && MEMORY_TAG_REGEX.containsMatchIn(answerCheck[0].groupValues[1])) {
            // 对齐 Twoyi 铁律：<add_memory> 严禁写在动作块内部
            return null
        }
        val outsideAnswer = if (answerCheck.size == 1) {
            raw.removeRange(answerCheck[0].range)
        } else {
            raw
        }
        val memories = extractMemories(outsideAnswer)

        val body = extractAnswerBody(raw) ?: return null
        val actions = scanPhoneActionCalls(body) ?: return null
        if (actions.size > MAX_BATCH_ACTIONS) return null
        if (actions.size > 1 && !isSafeSameScreenBatch(actions)) return null

        return PhoneAgentTurn(
            actions = actions,
            addedMemory = memories,
            thought = thought,
        )
    }

    private fun extractMemories(source: String): List<String> =
        MEMORY_TAG_REGEX.findAll(source)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .map { it.replace(Regex("\\s+"), " ").take(MAX_MEMORY_ITEM_CHARS) }
            .toList()

    /**
     * 同屏批处理安全约束：
     * 多动作批次中仅允许 `Tap`、`Type`、`TypeSecret` 组合（如聚焦输入框 + 输入文本 + 点击确定）；
     * `Launch`、`Back`、`Home`、`Swipe`、`Wait`、`Finish`、`TakeOver` 一律只能单步独占一轮。
     */
    private fun isSafeSameScreenBatch(actions: List<PhoneAgentAction>): Boolean =
        actions.all { action ->
            action is PhoneAgentAction.Tap ||
                action is PhoneAgentAction.Type ||
                action is PhoneAgentAction.TypeSecret
        }

    fun formatMalformedRepairPrompt(raw: String): String = buildString {
        append("格式错误：未解析出合法动作。")
        when {
            raw.contains('“') || raw.contains('”') || raw.contains('（') || raw.contains('）') || raw.contains('，') ->
                append("检测到全角标点，请仅使用英文半角引号 \"\"、括号 () 与逗号 ,。")
            raw.contains("<function_calls>") || raw.contains("<invoke") || raw.trimStart().startsWith("{") ->
                append("请勿输出 JSON 或 <function_calls> XML。")
            raw.contains("<answer>") && raw.contains("<add_memory>") &&
                Regex("<answer>[\\s\\S]*<add_memory>").containsMatchIn(raw) ->
                append("<add_memory> 必须写在 <answer> 之前，严禁写在 <answer> 内部。")
        }
        append("请严格只用 ASCII 标签重发：\n")
        append("<think>一句简短意图</think>\n")
        append("<answer>do(action=\"Tap\", index=0)</answer> 或 <answer>finish(message=\"已完成\")</answer>")
        append("\n需要密码/密钥时：<answer>do(action=\"Type_Secret\", index=0, secret_id=\"凭据ID\")</answer>")
    }

    const val CIRCUIT_BREAKER_MESSAGE =
        "连续三次输出畸形动作标记，已触发熔断停止以防止重试死循环。请检查手机模型协议兼容性或切换模型。"
}
