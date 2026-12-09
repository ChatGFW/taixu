package top.wkbin.taixu.harness.skill

import top.wkbin.taixu.harness.phoneAgentPoint
import top.wkbin.taixu.runtime.gui.GuiAutoDismissFinder
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.GuiSafetyRules
import top.wkbin.taixu.runtime.gui.ScreenObservation

/**
 * 确定性技能脚本回放引擎（净室移植自 dsh-Go `PhoneSkillScriptReplay`）。
 *
 * - 零模型消耗逐歩解析字面控件定位器并派发物理动作；
 * - 目标被良性权限/提示弹窗遮挡时，调用 [GuiAutoDismissFinder] 自动消解后原地重试；
 * - 派发前严格复核敏感确认词与密码输入字段，命中即中断退回 `VOID`（不误扣技能分）；
 * - 发生 `NOT_FOUND / AMBIGUOUS / EXPECT_FAILED` 漂移时记一次 `MISS`，并输出结构化
 *   `handoffNotes` 供 [PhoneAgentPilot] 直接从当前屏幕无缝切换视觉模型接力。
 */
class PhoneSkillScriptReplay(
    private val store: PhoneSkillStore,
    private val versionResolver: PhoneAppVersionResolver? = null,
) {
    interface SkillReplayHost {
        val ownPackageName: String get() = ""
        suspend fun observeScreen(): Pair<ScreenObservation?, Pair<Int, Int>?>
        suspend fun launchApp(packageName: String): Boolean
        suspend fun tapPixels(x: Int, y: Int, longPress: Boolean = false, doubleTap: Boolean = false): Pair<Boolean, String>
        suspend fun swipeRelative(x1: Int, y1: Int, x2: Int, y2: Int): Pair<Boolean, String>
        suspend fun setText(text: String): Pair<Boolean, String>
        suspend fun pressKey(key: String): Pair<Boolean, String>
        suspend fun waitMs(ms: Long)
        fun isSafeToContinue(): Boolean = true
        fun nanoTime(): Long = System.nanoTime()
    }

    enum class ReplayOutcome {
        DONE,
        NOT_FOUND,
        AMBIGUOUS,
        EXPECT_FAILED,
        SENSITIVE_BLOCKED,
        STOPPED,
        EXECUTION_FAILED,
    }

    data class ReplayStepTrace(
        val stepIndex: Int,
        val description: String,
        val completed: Boolean,
        val skippedOptional: Boolean = false,
        val autoDismissedLabels: List<String> = emptyList(),
        val detail: String = "",
    )

    data class ReplayReport(
        val skillName: String,
        val outcome: ReplayOutcome,
        val completedSteps: Int,
        val totalSteps: Int,
        val failedStepIndex: Int?,
        val traces: List<ReplayStepTrace>,
        val driftSummary: String?,
        val needsRelearn: Boolean,
        val handoffNotes: List<String>,
        val appVersionDrifts: List<AppVersionDrift> = emptyList(),
    )

    suspend fun replay(
        skillName: String,
        params: Map<String, String>,
        host: SkillReplayHost,
    ): ReplayReport? {
        val record = store.getRecord(skillName) ?: return null
        if (record.state == PhoneSkillState.DISABLED || record.state == PhoneSkillState.DRAFT) return null
        val script = store.readScript(skillName) ?: return null
        val plan = runCatching { script.bind(skillName, params) }.getOrNull() ?: return null
        val activeResolver = versionResolver ?: PhoneAppVersionResolverRegistry.defaultResolver
        val drifts = detectAppVersionDrifts(script.apps, activeResolver)
        return executeBoundPlan(plan, host, recordAccounting = true, appVersionDrifts = drifts)
    }

    suspend fun executeBoundPlan(
        plan: BoundPhonePlan,
        host: SkillReplayHost,
        recordAccounting: Boolean = true,
        appVersionDrifts: List<AppVersionDrift> = emptyList(),
    ): ReplayReport {
        val traces = mutableListOf<ReplayStepTrace>()
        val handoffNotes = mutableListOf<String>()
        appVersionDrifts.forEach { drift ->
            handoffNotes += "检测到应用版本变化（${drift.summary()}），若页面改版将由视觉模型接力。"
        }
        var completed = 0

        fun finish(
            outcome: ReplayOutcome,
            failedIdx: Int? = null,
            driftSummary: String? = null,
        ): ReplayReport {
            val accounting = when (outcome) {
                ReplayOutcome.DONE -> PhoneSkillOutcome.OK
                ReplayOutcome.NOT_FOUND, ReplayOutcome.AMBIGUOUS, ReplayOutcome.EXPECT_FAILED -> PhoneSkillOutcome.MISS
                ReplayOutcome.SENSITIVE_BLOCKED, ReplayOutcome.STOPPED, ReplayOutcome.EXECUTION_FAILED -> PhoneSkillOutcome.VOID
            }
            if (recordAccounting) {
                store.recordOutcome(plan.skillName, accounting)
            }
            if (driftSummary != null) {
                handoffNotes += driftSummary
            }
            val needsRelearn = outcome == ReplayOutcome.NOT_FOUND ||
                outcome == ReplayOutcome.AMBIGUOUS ||
                outcome == ReplayOutcome.EXPECT_FAILED
            return ReplayReport(
                skillName = plan.skillName,
                outcome = outcome,
                completedSteps = completed,
                totalSteps = plan.steps.size,
                failedStepIndex = failedIdx,
                traces = traces.toList(),
                driftSummary = driftSummary,
                needsRelearn = needsRelearn,
                handoffNotes = handoffNotes.toList(),
                appVersionDrifts = appVersionDrifts,
            )
        }

        for ((idx, step) in plan.steps.withIndex()) {
            val stepNum = idx + 1
            val desc = describeStep(step)
            if (!host.isSafeToContinue()) {
                val msg = "第 $stepNum 步前任务状态失效或人工介入，终止回放：$desc"
                traces += ReplayStepTrace(stepNum, desc, completed = false, detail = msg)
                return finish(ReplayOutcome.STOPPED, stepNum, msg)
            }

            val observed = host.observeScreen()
            var before = observed.first
            var size = observed.second
            val dismissed = mutableListOf<String>()

            val targetSelector = when (val act = step.action) {
                is SkillStepAction.Tap -> act.selector
                is SkillStepAction.TypeText -> act.selector
                else -> null
            }

            var resolvedNode: GuiNode? = null
            if (targetSelector != null) {
                val resolution = resolveWithAutoDismiss(
                    selector = targetSelector,
                    initialObs = before,
                    initialSize = size,
                    host = host,
                    dismissedOut = dismissed,
                )
                before = resolution.observation
                size = resolution.size
                when (val match = resolution.match) {
                    is PhoneSkillPostconditions.SelectorMatch.Found -> {
                        val node = match.node
                        val blockedReason = checkNodeSafety(node)
                        if (blockedReason != null) {
                            traces += ReplayStepTrace(stepNum, desc, completed = false, autoDismissedLabels = dismissed, detail = blockedReason)
                            return finish(ReplayOutcome.SENSITIVE_BLOCKED, stepNum, blockedReason)
                        }
                        resolvedNode = node
                    }
                    is PhoneSkillPostconditions.SelectorMatch.Ambiguous -> {
                        val msg = "第 $stepNum 步控件不唯一（命中 ${match.candidates.size} 个匹配项）：${targetSelector.describe()}"
                        traces += ReplayStepTrace(stepNum, desc, completed = false, autoDismissedLabels = dismissed, detail = msg)
                        return finish(ReplayOutcome.AMBIGUOUS, stepNum, msg)
                    }
                    PhoneSkillPostconditions.SelectorMatch.NotFound -> {
                        if (step.optional) {
                            traces += ReplayStepTrace(stepNum, desc, completed = true, skippedOptional = true, autoDismissedLabels = dismissed, detail = "可选步骤未出现，已跳过")
                            completed++
                            continue
                        }
                        val msg = "第 $stepNum 步找不到控件（界面可能已改版）：${targetSelector.describe()}"
                        traces += ReplayStepTrace(stepNum, desc, completed = false, autoDismissedLabels = dismissed, detail = msg)
                        return finish(ReplayOutcome.NOT_FOUND, stepNum, msg)
                    }
                }
            }

            val dispatchOutcome = dispatchAction(step, resolvedNode, size, host)
            if (!dispatchOutcome.first) {
                if (step.optional) {
                    traces += ReplayStepTrace(stepNum, desc, completed = true, skippedOptional = true, autoDismissedLabels = dismissed, detail = dispatchOutcome.second)
                    completed++
                    continue
                }
                val msg = "第 $stepNum 步执行失败：${dispatchOutcome.second}"
                traces += ReplayStepTrace(stepNum, desc, completed = false, autoDismissedLabels = dismissed, detail = msg)
                return finish(ReplayOutcome.EXECUTION_FAILED, stepNum, msg)
            }

            if (step.action is SkillStepAction.Wait) {
                host.waitMs(step.action.durationMs)
            } else {
                host.waitMs(DEFAULT_SETTLE_WAIT_MS)
            }

            val expectMet = awaitPostcondition(step.expect, step.timeoutMs, before, host, dismissed)
            if (!expectMet) {
                if (step.optional) {
                    traces += ReplayStepTrace(stepNum, desc, completed = true, skippedOptional = true, autoDismissedLabels = dismissed, detail = "可选步骤后置条件未触发，继续")
                    completed++
                    continue
                }
                val msg = "第 $stepNum 步后置校验超时未满足（界面状态未按预期变化）"
                traces += ReplayStepTrace(stepNum, desc, completed = false, autoDismissedLabels = dismissed, detail = msg)
                return finish(ReplayOutcome.EXPECT_FAILED, stepNum, msg)
            }

            completed++
            traces += ReplayStepTrace(stepNum, desc, completed = true, autoDismissedLabels = dismissed)
            handoffNotes += "$stepNum. [脚本回放] $desc：已完成校验"
        }

        return finish(ReplayOutcome.DONE)
    }

    private data class DismissResolution(
        val match: PhoneSkillPostconditions.SelectorMatch,
        val observation: ScreenObservation?,
        val size: Pair<Int, Int>?,
    )

    private suspend fun resolveWithAutoDismiss(
        selector: SkillSelector,
        initialObs: ScreenObservation?,
        initialSize: Pair<Int, Int>?,
        host: SkillReplayHost,
        dismissedOut: MutableList<String>,
    ): DismissResolution {
        var obs = initialObs ?: return DismissResolution(PhoneSkillPostconditions.SelectorMatch.NotFound, null, initialSize)
        var size = initialSize
        var match = PhoneSkillPostconditions.resolveSelector(selector, obs)
        var attempts = 0

        while (match is PhoneSkillPostconditions.SelectorMatch.NotFound && attempts < MAX_AUTO_DISMISS_PER_STEP) {
            val height = size?.second ?: 2400
            val candidate = GuiAutoDismissFinder.findCandidate(obs, host.ownPackageName, height) ?: break
            val tap = host.tapPixels(candidate.centerX, candidate.centerY)
            if (!tap.first) break
            dismissedOut += candidate.label
            host.waitMs(AUTO_DISMISS_SETTLE_MS)
            if (!host.isSafeToContinue()) break
            val refreshed = host.observeScreen()
            obs = refreshed.first ?: break
            size = refreshed.second ?: size
            match = PhoneSkillPostconditions.resolveSelector(selector, obs)
            attempts++
        }
        return DismissResolution(match, obs, size)
    }

    private suspend fun dispatchAction(
        step: BoundSkillStep,
        node: GuiNode?,
        size: Pair<Int, Int>?,
        host: SkillReplayHost,
    ): Pair<Boolean, String> = when (val act = step.action) {
        is SkillStepAction.Launch -> {
            val ok = host.launchApp(act.packageName)
            ok to if (ok) "启动 ${act.packageName}" else "启动失败 ${act.packageName}"
        }
        is SkillStepAction.Tap -> {
            val n = node ?: return false to "未解析到点击目标"
            host.tapPixels(n.centerX, n.centerY, longPress = act.longPress, doubleTap = act.doubleTap)
        }
        is SkillStepAction.TypeText -> {
            val text = step.boundText ?: return false to "缺少输入参数值"
            if (node != null) {
                val tap = host.tapPixels(node.centerX, node.centerY)
                if (!tap.first) return false to "聚焦输入框失败：${tap.second}"
                host.waitMs(180L)
            }
            host.setText(text)
        }
        is SkillStepAction.Key -> host.pressKey(act.key)
        is SkillStepAction.Swipe -> {
            val (w, h) = size ?: return false to "未知屏幕尺寸，无法换算滑动坐标"
            host.swipeRelative(
                phoneAgentPoint(act.x1, w),
                phoneAgentPoint(act.y1, h),
                phoneAgentPoint(act.x2, w),
                phoneAgentPoint(act.y2, h),
            )
        }
        is SkillStepAction.Wait -> true to "等待 ${act.durationMs}ms"
    }

    private suspend fun awaitPostcondition(
        condition: SkillPostcondition,
        timeoutMs: Long,
        before: ScreenObservation?,
        host: SkillReplayHost,
        dismissedOut: MutableList<String>,
    ): Boolean {
        val startNanos = host.nanoTime()
        val budgetNanos = timeoutMs.coerceAtLeast(200L) * 1_000_000L
        var currentBefore = before
        while (true) {
            if (!host.isSafeToContinue()) return false
            val (after, size) = host.observeScreen()
            if (after != null && PhoneSkillPostconditions.checkCondition(condition, after, currentBefore)) {
                return true
            }
            if (after != null && dismissedOut.size < MAX_AUTO_DISMISS_PER_STEP) {
                val height = size?.second ?: 2400
                val candidate = GuiAutoDismissFinder.findCandidate(after, host.ownPackageName, height)
                if (candidate != null) {
                    val tap = host.tapPixels(candidate.centerX, candidate.centerY)
                    if (tap.first) {
                        dismissedOut += candidate.label
                        host.waitMs(AUTO_DISMISS_SETTLE_MS)
                        currentBefore = host.observeScreen().first ?: currentBefore
                        continue
                    }
                }
            }
            if ((host.nanoTime() - startNanos) >= budgetNanos) return false
            host.waitMs(POSTCONDITION_POLL_MS)
        }
    }

    private fun checkNodeSafety(node: GuiNode): String? {
        val label = node.text.ifBlank { node.contentDesc }
        GuiSafetyRules.detectSensitiveConfirmWord(label, node.resourceId)?.let { word ->
            return "回放安全拦截：目标涉及敏感确认词「$word」，需转交人工或模型确认"
        }
        if (GuiSafetyRules.isSecretField(label, node.resourceId, node.className)) {
            return "回放安全拦截：目标涉及密码/验证码敏感输入字段"
        }
        return null
    }

    private fun describeStep(step: BoundSkillStep): String = when (val act = step.action) {
        is SkillStepAction.Launch -> "打开应用 ${act.packageName}"
        is SkillStepAction.Tap -> "点击 ${act.selector.describe()}"
        is SkillStepAction.TypeText -> "向 ${act.selector?.describe() ?: "当前焦点"} 填入参数 ${act.paramName}"
        is SkillStepAction.Key -> "按键 ${act.key}"
        is SkillStepAction.Swipe -> "滑动 (${act.x1},${act.y1})→(${act.x2},${act.y2})"
        is SkillStepAction.Wait -> "等待 ${act.durationMs}ms"
    }

    companion object {
        private const val MAX_AUTO_DISMISS_PER_STEP = 2
        private const val AUTO_DISMISS_SETTLE_MS = 300L
        private const val DEFAULT_SETTLE_WAIT_MS = 250L
        private const val POSTCONDITION_POLL_MS = 250L
    }
}
