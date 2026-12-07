package top.wkbin.taixu.harness.session

import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.CapabilityEvent
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.ModelSwitchEvent
import top.wkbin.taixu.harness.SkillSuggestion
import top.wkbin.taixu.harness.TaskDelivery
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.TurnChangesEvent
import top.wkbin.taixu.harness.UserMessage

/**
 * 会话历史结构化过滤条件：支持纯关键词检索、纯结构化筛选（按工具名 / 角色 / 报错状态 / 时间窗）或组合检索。
 */
data class HistorySearchFilter(
    val query: String = "",
    val toolName: String? = null,
    val role: String? = null,
    val onlyErrors: Boolean = false,
    val sinceMs: Long? = null,
    val untilMs: Long? = null,
) {
    val trimmedQuery: String = query.trim()
    val normalizedToolName: String? = toolName?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
    val normalizedRole: String? = role?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()

    val hasStructuredConstraint: Boolean
        get() = normalizedToolName != null ||
            normalizedRole != null ||
            onlyErrors ||
            sinceMs != null ||
            untilMs != null

    val isEmpty: Boolean
        get() = trimmedQuery.isEmpty() && !hasStructuredConstraint

    fun summaryLabel(): String = buildList {
        if (trimmedQuery.isNotEmpty()) add("query=\"$trimmedQuery\"")
        normalizedToolName?.let { add("tool_name=$it") }
        normalizedRole?.let { add("role=$it") }
        if (onlyErrors) add("only_errors=true")
        sinceMs?.let { add("since_ms=$it") }
        untilMs?.let { add("until_ms=$it") }
    }.joinToString(", ")
}

internal object SessionHistoryMatcher {
    private val SEARCH_TERM_SEPARATOR = Regex("[\\s,，;；|]+")

    fun filterAndScore(
        messages: List<HarnessMessage>,
        filter: HistorySearchFilter,
        limit: Int,
        searchableText: (HarnessMessage) -> String,
    ): List<SessionTreeStore.SearchHit> {
        if (filter.isEmpty) return emptyList()
        val resultsByCallId = messages.filterIsInstance<ToolResult>().groupBy { it.toolCallId }
        val callsById = messages.filterIsInstance<ToolCall>().associateBy { it.id }
        val needle = filter.trimmedQuery
        val terms = if (needle.isEmpty()) emptyList() else needle.split(SEARCH_TERM_SEPARATOR).filter { it.isNotBlank() }

        return messages.withIndex().mapNotNull { (index, message) ->
            if (!matchesStructured(message, filter, callsById, resultsByCallId)) return@mapNotNull null
            if (needle.isEmpty()) {
                return@mapNotNull ScoredHit(message, index, score = 1)
            }
            val relatedText = when (message) {
                is ToolCall -> resultsByCallId[message.id].orEmpty().joinToString("\n") { searchableText(it) }
                is ToolResult -> callsById[message.toolCallId]?.let(searchableText).orEmpty()
                else -> ""
            }
            val haystack = searchableText(message) + "\n" + relatedText
            val exactMatch = haystack.contains(needle, ignoreCase = true)
            val matchedTerms = terms.count { haystack.contains(it, ignoreCase = true) }
            if (!exactMatch && (terms.isEmpty() || matchedTerms != terms.size)) null
            else ScoredHit(message, index, if (exactMatch) matchedTerms + 2 else matchedTerms)
        }.sortedWith(compareByDescending<ScoredHit> { it.score }.thenByDescending { it.index })
            .take(limit.coerceIn(1, 20))
            .map { SessionTreeStore.SearchHit(it.message, it.index) }
    }

    private fun matchesStructured(
        message: HarnessMessage,
        filter: HistorySearchFilter,
        callsById: Map<String, ToolCall>,
        resultsByCallId: Map<String, List<ToolResult>>,
    ): Boolean {
        if (filter.sinceMs != null && message.createdAt < filter.sinceMs) return false
        if (filter.untilMs != null && message.createdAt > filter.untilMs) return false
        if (filter.normalizedRole != null && !matchesRole(message, filter.normalizedRole)) return false
        if (filter.onlyErrors && !matchesError(message, resultsByCallId)) return false
        if (filter.normalizedToolName != null && !matchesToolName(message, filter.normalizedToolName, callsById)) {
            return false
        }
        return true
    }

    private fun matchesRole(message: HarnessMessage, role: String): Boolean = when (role) {
        "user" -> message is UserMessage
        "assistant" -> message is AssistantText
        "tool" -> message is ToolCall || message is ToolResult
        "tool_call" -> message is ToolCall
        "tool_result" -> message is ToolResult
        "event", "system" -> message is CapabilityEvent ||
            message is SkillSuggestion ||
            message is TaskDelivery ||
            message is ModelSwitchEvent ||
            message is TurnChangesEvent
        else -> false
    }

    private fun matchesError(
        message: HarnessMessage,
        resultsByCallId: Map<String, List<ToolResult>>,
    ): Boolean = when (message) {
        is ToolResult -> !message.success && !message.awaitingApproval
        is ToolCall -> resultsByCallId[message.id]?.any { !it.success && !it.awaitingApproval } == true
        else -> false
    }

    private fun matchesToolName(
        message: HarnessMessage,
        expectedTool: String,
        callsById: Map<String, ToolCall>,
    ): Boolean {
        val call = when (message) {
            is ToolCall -> message
            is ToolResult -> callsById[message.toolCallId]
            else -> null
        } ?: return false
        val candidates = buildList {
            add(call.tool.name.lowercase())
            call.rawToolName?.lowercase()?.let(::add)
            call.args["tool"]?.jsonPrimitive?.contentOrNull?.lowercase()?.let(::add)
            call.args["server"]?.jsonPrimitive?.contentOrNull?.lowercase()?.let(::add)
            call.args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.let(::add)
        }
        return candidates.any { candidate ->
            candidate == expectedTool || candidate.contains(expectedTool)
        }
    }

    private data class ScoredHit(val message: HarnessMessage, val index: Int, val score: Int)
}
