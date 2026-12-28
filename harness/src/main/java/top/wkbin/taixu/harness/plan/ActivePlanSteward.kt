package top.wkbin.taixu.harness.plan

import top.wkbin.taixu.core.database.AgentApprovalRepository
import top.wkbin.taixu.core.database.AgentContextRepository
import top.wkbin.taixu.core.model.RunMode
import top.wkbin.taixu.harness.ApiMessage

/**
 * Coordinates mid-run plan-sync nudges, end-of-turn completion reconciliation,
 * and archiving of already-completed plans when a new user turn begins.
 */
class ActivePlanSteward(
    private val agentContextDao: AgentContextRepository,
    private val approvalRepository: AgentApprovalRepository? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun archiveCompletedPlanOnNewTurn(sessionId: String) {
        if (sessionId.isBlank()) return
        val plan = runCatching { agentContextDao.getActivePlan(sessionId) }.getOrNull() ?: return
        if (plan.status == "active" && !ActivePlanMutator.hasIncompleteSteps(plan.stepsJson)) {
            val summary = ActivePlanMutator.summarize(plan.stepsJson)
            if (summary.total > 0 && summary.completed >= summary.total) {
                runCatching { agentContextDao.savePlan(plan.copy(status = "completed", updatedAt = now())) }
            }
        }
    }

    fun beginRun(sessionId: String, runStartedAt: Long): RunPlanMonitor =
        RunPlanMonitor(sessionId = sessionId, runStartedAt = runStartedAt)

    inner class RunPlanMonitor(
        private val sessionId: String,
        private val runStartedAt: Long,
    ) {
        private var lastSeenUpdatedAt: Long? = null
        private var roundsWithoutPlanSync: Int = 0
        private var totalToolRoundsExecuted: Int = 0
        private var planTouchedInRun: Boolean = false

        suspend fun onToolRoundCompleted(toolCallCount: Int) {
            if (toolCallCount <= 0 || sessionId.isBlank()) return
            totalToolRoundsExecuted++
            val plan = runCatching { agentContextDao.getActivePlan(sessionId) }.getOrNull()
            if (plan == null) {
                lastSeenUpdatedAt = null
                roundsWithoutPlanSync = 0
                return
            }
            if (plan.updatedAt != lastSeenUpdatedAt) {
                if (lastSeenUpdatedAt != null || plan.updatedAt >= runStartedAt) {
                    planTouchedInRun = true
                }
                lastSeenUpdatedAt = plan.updatedAt
                roundsWithoutPlanSync = 0
            } else {
                roundsWithoutPlanSync++
            }
        }

        suspend fun ephemeralReminder(): List<ApiMessage> {
            if (roundsWithoutPlanSync < NUDGE_INTERVAL_ROUNDS || sessionId.isBlank()) return emptyList()
            val plan = runCatching { agentContextDao.getActivePlan(sessionId) }.getOrNull() ?: return emptyList()
            val summary = ActivePlanMutator.summarize(plan.stepsJson)
            if (summary.total == 0 || summary.completed >= summary.total) return emptyList()
            roundsWithoutPlanSync = 0
            val pendingLines = summary.steps
                .filter { !ActivePlanMutator.isCompletedStatus(it.status) }
                .take(MAX_REMINDER_STEPS)
                .joinToString("\n") { "- #${it.id}: ${it.title}" }
            val text = buildString {
                appendLine("<plan_sync_reminder>")
                appendLine("当前任务看板进度为 ${summary.completed}/${summary.total}，已连续执行 $NUDGE_INTERVAL_ROUNDS 轮工具调用未更新看板。")
                appendLine("以下未勾选步骤如已完成，请在本轮随手调用 plan(action=\"advance\", completed_steps=[...]) 或 plan(action=\"advance\") 同步勾选；在给出最终总结前请确认所有已完成步骤都已打勾：")
                append(pendingLines)
                append("\n</plan_sync_reminder>")
            }
            return listOf(ApiMessage(role = "user", content = text))
        }

        suspend fun settleOnRunCompleted(sessionRunMode: String?, finalAssistantText: String?) {
            if (sessionId.isBlank()) return
            val runMode = sessionRunMode?.let(RunMode::fromId)
                ?: runCatching { approvalRepository?.currentRunMode() }.getOrNull()
                ?: RunMode.BUILD
            if (runMode == RunMode.PLAN) return
            val hadSubstantiveWork = totalToolRoundsExecuted >= 2 || (planTouchedInRun && totalToolRoundsExecuted >= 1)
            if (!hadSubstantiveWork) return
            if (finalAssistantText.isNullOrBlank() || looksLikeUnfinishedHandoff(finalAssistantText)) return
            val plan = runCatching { agentContextDao.getActivePlan(sessionId) }.getOrNull() ?: return
            if (plan.status != "active" || !ActivePlanMutator.hasIncompleteSteps(plan.stepsJson)) return
            val completedJson = ActivePlanMutator.markAllCompleted(plan.stepsJson)
            runCatching {
                agentContextDao.savePlan(
                    plan.copy(
                        stepsJson = completedJson,
                        status = "active",
                        updatedAt = now(),
                    ),
                )
            }
        }
    }

    internal companion object {
        const val NUDGE_INTERVAL_ROUNDS = 3
        private const val MAX_REMINDER_STEPS = 8

        private val UNFINISHED_HANDOFF_CUES = listOf(
            "尚未完成", "未能完成", "无法继续", "暂时停止", "已暂停",
            "等待确认", "等待你的确认", "请确认是否", "是否继续", "要不要继续",
            "需要你提供", "请先提供", "需要人工", "当前受阻", "遇到阻塞",
            "blocked", "cannot proceed", "need your confirmation",
            "would you like me to", "let me know if you want me to",
        )

        fun looksLikeUnfinishedHandoff(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return true
            val lastLine = trimmed.lineSequence().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (lastLine.endsWith("?") || lastLine.endsWith("？")) return true
            val tail = trimmed.takeLast(300).lowercase()
            return UNFINISHED_HANDOFF_CUES.any { it in tail }
        }
    }
}
