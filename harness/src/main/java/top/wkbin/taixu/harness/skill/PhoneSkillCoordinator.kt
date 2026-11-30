package top.wkbin.taixu.harness.skill

/**
 * 衔接 [PhoneAgentPilot] 与 [PhoneSkillStore] 的轻量协调器：
 * - 任务前检索匹配的可复用技能摘要并注入提示；
 * - 任务无人工接管/取消且至少 3 步成功完成时，自动起草一份经脱敏的 5 节待确认技能草稿；
 * - 任务结束时按实际结果回写匹配技能的 `OK` / `MISS` / `VOID` 状态。
 */
class PhoneSkillCoordinator(
    private val store: PhoneSkillStore,
) {
    fun findPromptHints(goal: String, packageName: String): Pair<List<PhoneSkillRecord>, String?> {
        val matched = store.matchForTask(goal, packageName, limit = MAX_HINT_SKILLS)
        if (matched.isEmpty()) return emptyList<PhoneSkillRecord>() to null
        val text = buildString {
            appendLine("【可参考的既有手机技能索引】")
            matched.forEachIndexed { idx, skill ->
                val badge = if (skill.state == PhoneSkillState.TRIAL) "[试用]" else "[常用]"
                appendLine("${idx + 1}. $badge ${skill.displayName}（${skill.name}）：${skill.description}")
            }
        }.trimEnd()
        return matched to text
    }

    fun onTaskFinished(
        session: String,
        goal: String,
        packageName: String,
        notes: List<String>,
        success: Boolean,
        cleanRun: Boolean,
        matchedSkills: List<PhoneSkillRecord>,
        modelOrNetworkFailure: Boolean = false,
    ): PhoneSkillRecord? {
        val outcome = when {
            modelOrNetworkFailure -> PhoneSkillOutcome.VOID
            success -> PhoneSkillOutcome.OK
            else -> PhoneSkillOutcome.MISS
        }
        matchedSkills.forEach { store.recordOutcome(it.name, outcome) }
        if (!success || !cleanRun || notes.size < MIN_LEARNABLE_STEPS) return null

        val slug = buildSlug(packageName, goal)
        val apps = packageName.trim().takeIf { it.contains('.') }?.let { listOf(it) } ?: emptyList()
        val body = buildString {
            appendLine("## 入口")
            appendLine(if (apps.isNotEmpty()) "打开目标应用 ${apps.first()}，确认处于初始或首页状态。" else "从桌面或目标应用首页进入对应流程。")
            appendLine("## 步骤")
            notes.take(10).forEach { stepLine -> appendLine("- $stepLine") }
            appendLine("## 容易出错的地方")
            appendLine("- 页面未完全加载时先等待画面稳定再点击。")
            appendLine("## 怎样算办成")
            appendLine("目标「$goal」在界面上呈现明确的完成反馈。")
            appendLine("## 什么时候停下交给你")
            appendLine("遇到身份凭证输入、交易付款确认或系统高危授权弹窗时立即交还人工处理。")
        }
        val record = PhoneSkillRecord(
            name = slug,
            displayName = goal.trim().take(24).ifEmpty { "手机操作技能" },
            description = "完成「${goal.trim().take(48)}」的手机操作步骤",
            whenToUse = goal.trim().take(80),
            apps = apps,
            state = PhoneSkillState.DRAFT,
            learnedFrom = session,
        )
        return store.saveDraft(record, body).getOrNull()
    }

    private fun buildSlug(packageName: String, goal: String): String {
        val appPart = packageName.substringAfterLast('.').lowercase().replace(Regex("[^a-z0-9]+"), "-")
            .trim('-').take(16).ifEmpty { "task" }
        val hash = Integer.toHexString((packageName + ":" + goal).hashCode()).lowercase()
        return "phone-$appPart-$hash".take(58)
    }

    companion object {
        private const val MAX_HINT_SKILLS = 8
        private const val MIN_LEARNABLE_STEPS = 3
    }
}
