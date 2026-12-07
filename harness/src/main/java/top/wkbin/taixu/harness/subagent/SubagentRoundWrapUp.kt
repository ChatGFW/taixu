package top.wkbin.taixu.harness.subagent

import top.wkbin.taixu.harness.ResponsesTurn
import top.wkbin.taixu.harness.SubagentTimeBudget

internal fun shouldWrapUpSubagent(deadlineAtMs: Long?, runStartedAtMs: Long, nowMs: Long): Boolean {
    if (deadlineAtMs == null) return false
    val totalBudgetMs = deadlineAtMs - runStartedAtMs
    val windowMs = if (totalBudgetMs in 1..SubagentTimeBudget.WRAP_UP_WINDOW_MS) {
        (totalBudgetMs / 4).coerceAtLeast(15_000L)
    } else {
        SubagentTimeBudget.WRAP_UP_WINDOW_MS
    }
    return deadlineAtMs - nowMs <= windowMs
}

internal fun sanitizeResponsesTurnForSkippedTools(
    responsesTurn: ResponsesTurn?,
    hasToolCalls: Boolean,
    willExecuteTools: Boolean,
): ResponsesTurn? = if (hasToolCalls && !willExecuteTools) null else responsesTurn
