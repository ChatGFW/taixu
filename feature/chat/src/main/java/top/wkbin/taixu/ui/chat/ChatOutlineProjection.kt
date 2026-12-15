package top.wkbin.taixu.ui.chat

import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.UserMessage

internal data class ChatOutlineEntry(
    val id: String,
    val turnIndex: Int,
    val fromUser: Boolean,
    val summary: String,
    val createdAt: Long,
    val toolCallCount: Int = 0,
)

/**
 * 将平铺消息流投影为带轮次号与工具调用计数的结构化大纲（净室借鉴自 dsh-Go 轨迹轮次目录）。
 */
internal fun projectChatOutline(messages: List<HarnessMessage>): List<ChatOutlineEntry> {
    val result = mutableListOf<ChatOutlineEntry>()
    var currentTurn = 0
    var pendingTools = 0
    var lastAssistantIndexInTurn = -1

    for (msg in messages) {
        when (msg) {
            is UserMessage -> {
                if (lastAssistantIndexInTurn >= 0 && pendingTools > 0) {
                    val prev = result[lastAssistantIndexInTurn]
                    result[lastAssistantIndexInTurn] = prev.copy(toolCallCount = prev.toolCallCount + pendingTools)
                }
                pendingTools = 0
                lastAssistantIndexInTurn = -1
                val summary = firstNonBlankLine(msg.text)
                if (summary != null) {
                    currentTurn++
                    result += ChatOutlineEntry(
                        id = msg.id,
                        turnIndex = currentTurn,
                        fromUser = true,
                        summary = summary,
                        createdAt = msg.createdAt,
                    )
                }
            }
            is ToolCall -> {
                pendingTools++
            }
            is AssistantText -> {
                val summary = firstNonBlankLine(msg.text)
                if (summary != null) {
                    val turn = if (currentTurn == 0) 1.also { currentTurn = 1 } else currentTurn
                    result += ChatOutlineEntry(
                        id = msg.id,
                        turnIndex = turn,
                        fromUser = false,
                        summary = summary,
                        createdAt = msg.createdAt,
                        toolCallCount = pendingTools,
                    )
                    pendingTools = 0
                    lastAssistantIndexInTurn = result.lastIndex
                }
            }
            else -> Unit
        }
    }
    if (lastAssistantIndexInTurn >= 0 && pendingTools > 0) {
        val prev = result[lastAssistantIndexInTurn]
        result[lastAssistantIndexInTurn] = prev.copy(toolCallCount = prev.toolCallCount + pendingTools)
    }
    return result
}

internal fun filterChatOutline(
    entries: List<ChatOutlineEntry>,
    query: String,
    onlyUserQuestions: Boolean,
): List<ChatOutlineEntry> {
    val q = query.trim()
    return entries.filter { entry ->
        (!onlyUserQuestions || entry.fromUser) &&
            (q.isEmpty() || entry.summary.contains(q, ignoreCase = true) || "#${entry.turnIndex}" == q)
    }
}

private fun firstNonBlankLine(text: String): String? =
    text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(OUTLINE_SUMMARY_MAX)

private const val OUTLINE_SUMMARY_MAX = 120
