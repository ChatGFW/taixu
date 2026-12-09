package top.wkbin.taixu.harness.plan

import android.os.SystemClock
import top.wkbin.taixu.harness.PhoneAgentAction
import top.wkbin.taixu.harness.phoneAgentPoint
import top.wkbin.taixu.harness.skill.PhoneSkillScriptCompiler
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation

/**
 * 端侧多步计划解释器宿主契约（隔离物理驱动与观测刷新，支持纯 JVM 单测）。
 */
internal interface PhonePlanHost {
    val ownPackageName: String
    suspend fun observe(): Pair<ScreenObservation?, Pair<Int, Int>?>
    suspend fun tapPixels(x: Int, y: Int, doubleTap: Boolean, longPress: Boolean): Pair<Boolean, String>
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Pair<Boolean, String>
    suspend fun setText(text: String): Pair<Boolean, String>
    suspend fun typeSecret(secretId: String): Pair<Boolean, String>
    suspend fun pressKey(key: String): Pair<Boolean, String>
    suspend fun launchApp(app: String): Pair<Boolean, String>
    suspend fun dismissPopup(observation: ScreenObservation?, displayHeight: Int): GuiNode?
    suspend fun delayMs(ms: Long)
    fun isSafeToContinue(): Boolean
    fun isProtectedPage(observation: ScreenObservation, displayHeight: Int): String?
}

/**
 * 确定性多步计划解释器（借鉴 dsh-Go `PhoneInterpreter`）：
 *
 * - 任何物理动作注入后立刻将 `frameCurrent` 置假，后续选择控件或评估条件前强制重读屏幕；
 * - 每步动作前校验受保护页、并发中断标志与总耗时预算；
 * - 同步输出 `RecordedSkillStep` 供上层沉淀确定性技能脚本。
 */
internal class PhonePlanInterpreter(
    private val host: PhonePlanHost,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    suspend fun execute(
        plan: PhonePlan,
        budgetMs: Long = 25_000L,
        initialObservation: ScreenObservation? = null,
        initialSize: Pair<Int, Int>? = null,
    ): PhonePlanResult {
        val deadlineMs = clockMs() + budgetMs.coerceIn(1_000L, 60_000L)
        var currentObs: ScreenObservation? = initialObservation
        var currentSize: Pair<Int, Int>? = initialSize
        var frameCurrent = initialObservation != null && initialSize != null
        val receipts = ArrayList<String>(plan.steps.size)
        val recorded = ArrayList<PhoneSkillScriptCompiler.RecordedSkillStep>(plan.steps.size)
        var completed = 0

        suspend fun ensureFreshFrame(): Pair<ScreenObservation, Pair<Int, Int>>? {
            if (frameCurrent && currentObs != null && currentSize != null) {
                return currentObs!! to currentSize!!
            }
            val (obs, sz) = host.observe()
            currentObs = obs
            if (sz != null) currentSize = sz
            frameCurrent = obs != null && currentSize != null
            return if (obs != null && currentSize != null) obs to currentSize!! else null
        }

        fun abort(
            status: PhonePlanStatus,
            reason: String,
        ): PhonePlanResult {
            receipts += reason
            return PhonePlanResult(
                status = status,
                completedSteps = completed,
                totalSteps = plan.steps.size,
                receipts = receipts,
                failureReason = reason,
                lastObservation = currentObs,
                recordedSteps = recorded,
            )
        }

        for ((idx, step) in plan.steps.withIndex()) {
            val stepNo = idx + 1
            if (!host.isSafeToContinue()) {
                return abort(PhonePlanStatus.INTERRUPTED, "步骤 $stepNo 中止：人工介入或任务已暂停")
            }
            if (clockMs() >= deadlineMs) {
                return abort(PhonePlanStatus.TIMED_OUT, "步骤 $stepNo 超出多步计划总时长预算")
            }

            when (step) {
                is PhonePlanStep.TapTarget -> {
                    val (obs, sz) = ensureFreshFrame()
                        ?: return abort(PhonePlanStatus.TARGET_NOT_FOUND, "步骤 $stepNo 无法读取屏幕控件树")
                    host.isProtectedPage(obs, sz.second)?.let { blockReason ->
                        return abort(PhonePlanStatus.SAFETY_BLOCKED, blockReason)
                    }
                    val node = when (val match = PhoneSelectorMatcher.resolve(step.selector, obs)) {
                        is PhoneSelectorMatcher.MatchResult.Matched -> match.node
                        PhoneSelectorMatcher.MatchResult.NotFound ->
                            return abort(PhonePlanStatus.TARGET_NOT_FOUND, "步骤 $stepNo 未找到目标 ${step.selector.describe()}")
                        is PhoneSelectorMatcher.MatchResult.Ambiguous ->
                            return abort(PhonePlanStatus.TARGET_AMBIGUOUS, "步骤 $stepNo 命中 ${match.count} 个歧义控件（${step.selector.describe()}）")
                    }
                    val (ok, msg) = host.tapPixels(node.centerX, node.centerY, step.doubleTap, step.longPress)
                    if (!ok) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 点击失败：$msg")
                    frameCurrent = false
                    host.delayMs(320L)
                    val (afterObs, _) = host.observe().also { currentObs = it.first; if (it.second != null) currentSize = it.second }
                    frameCurrent = afterObs != null && currentSize != null
                    val recordedAction = when {
                        step.doubleTap -> PhoneAgentAction.DoubleTap(node.centerX, node.centerY, node.id)
                        step.longPress -> PhoneAgentAction.LongPress(node.centerX, node.centerY, node.id)
                        else -> PhoneAgentAction.Tap(node.centerX, node.centerY, node.id)
                    }
                    recorded += PhoneSkillScriptCompiler.RecordedSkillStep(recordedAction, node, obs, afterObs, succeeded = true)
                    receipts += "$stepNo. 点击「${node.text.ifBlank { node.contentDesc }.ifBlank { "#${node.id}" }}」"
                }

                is PhonePlanStep.TypeTarget -> {
                    val (beforeObs, sz) = ensureFreshFrame()
                        ?: return abort(PhonePlanStatus.TARGET_NOT_FOUND, "步骤 $stepNo 无法读取屏幕控件树")
                    host.isProtectedPage(beforeObs, sz.second)?.let { blockReason ->
                        return abort(PhonePlanStatus.SAFETY_BLOCKED, blockReason)
                    }
                    var targetNode: GuiNode? = null
                    if (step.selector != null && !step.selector.isEmpty()) {
                        targetNode = when (val match = PhoneSelectorMatcher.resolve(step.selector, beforeObs)) {
                            is PhoneSelectorMatcher.MatchResult.Matched -> match.node
                            PhoneSelectorMatcher.MatchResult.NotFound ->
                                return abort(PhonePlanStatus.TARGET_NOT_FOUND, "步骤 $stepNo 未找到输入框 ${step.selector.describe()}")
                            is PhoneSelectorMatcher.MatchResult.Ambiguous ->
                                return abort(PhonePlanStatus.TARGET_AMBIGUOUS, "步骤 $stepNo 输入框匹配到 ${match.count} 个歧义目标")
                        }
                        val (focusOk, focusMsg) = host.tapPixels(targetNode.centerX, targetNode.centerY, doubleTap = false, longPress = false)
                        if (!focusOk) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 聚焦输入框失败：$focusMsg")
                        host.delayMs(180L)
                    }
                    val (typeOk, typeMsg) = host.setText(step.text)
                    if (!typeOk) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 输入失败：$typeMsg")
                    frameCurrent = false
                    host.delayMs(260L)
                    val (afterObs, _) = host.observe().also { currentObs = it.first; if (it.second != null) currentSize = it.second }
                    frameCurrent = afterObs != null && currentSize != null
                    recorded += PhoneSkillScriptCompiler.RecordedSkillStep(
                        action = PhoneAgentAction.Type(step.text, targetNode?.id),
                        resolvedNode = targetNode,
                        before = beforeObs,
                        after = afterObs,
                        succeeded = true,
                    )
                    receipts += "$stepNo. 输入「${step.text.take(16)}」"
                }

                is PhonePlanStep.TypeSecretTarget -> {
                    val (beforeObs, sz) = ensureFreshFrame()
                        ?: return abort(PhonePlanStatus.TARGET_NOT_FOUND, "步骤 $stepNo 无法读取屏幕控件树")
                    host.isProtectedPage(beforeObs, sz.second)?.let { blockReason ->
                        return abort(PhonePlanStatus.SAFETY_BLOCKED, blockReason)
                    }
                    if (step.selector != null && !step.selector.isEmpty()) {
                        val node = when (val match = PhoneSelectorMatcher.resolve(step.selector, beforeObs)) {
                            is PhoneSelectorMatcher.MatchResult.Matched -> match.node
                            PhoneSelectorMatcher.MatchResult.NotFound ->
                                return abort(PhonePlanStatus.TARGET_NOT_FOUND, "步骤 $stepNo 未找到凭据框 ${step.selector.describe()}")
                            is PhoneSelectorMatcher.MatchResult.Ambiguous ->
                                return abort(PhonePlanStatus.TARGET_AMBIGUOUS, "步骤 $stepNo 凭据框匹配到 ${match.count} 个歧义目标")
                        }
                        val (focusOk, focusMsg) = host.tapPixels(node.centerX, node.centerY, doubleTap = false, longPress = false)
                        if (!focusOk) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 聚焦失败：$focusMsg")
                        host.delayMs(180L)
                    }
                    val (secOk, secMsg) = host.typeSecret(step.secretId)
                    if (!secOk) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 填入凭据失败：$secMsg")
                    frameCurrent = false
                    host.delayMs(260L)
                    receipts += "$stepNo. 填入凭据(${step.secretId})"
                }

                is PhonePlanStep.SwipeAction -> {
                    val (_, sz) = ensureFreshFrame()
                        ?: return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 无法获取屏幕尺寸")
                    val (ok, msg) = host.swipe(
                        phoneAgentPoint(step.x1, sz.first),
                        phoneAgentPoint(step.y1, sz.second),
                        phoneAgentPoint(step.x2, sz.first),
                        phoneAgentPoint(step.y2, sz.second),
                    )
                    if (!ok) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 滑动失败：$msg")
                    frameCurrent = false
                    host.delayMs(350L)
                    receipts += "$stepNo. 滑动画面"
                }

                is PhonePlanStep.PressKey -> {
                    val (ok, msg) = host.pressKey(step.key)
                    if (!ok) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 按键 ${step.key} 失败：$msg")
                    frameCurrent = false
                    host.delayMs(350L)
                    receipts += "$stepNo. 按下 ${step.key}"
                }

                is PhonePlanStep.LaunchApp -> {
                    val (ok, msg) = host.launchApp(step.app)
                    if (!ok) return abort(PhonePlanStatus.ACTION_FAILED, "步骤 $stepNo 打开 ${step.app} 失败：$msg")
                    frameCurrent = false
                    host.delayMs(850L)
                    val (afterObs, _) = host.observe().also { currentObs = it.first; if (it.second != null) currentSize = it.second }
                    frameCurrent = afterObs != null && currentSize != null
                    recorded += PhoneSkillScriptCompiler.RecordedSkillStep(
                        action = PhoneAgentAction.Launch(step.app),
                        after = afterObs,
                        succeeded = true,
                    )
                    receipts += "$stepNo. 打开 ${step.app}"
                }

                is PhonePlanStep.WaitFor -> {
                    val waitEnd = minOf(deadlineMs, clockMs() + step.timeoutMs)
                    var met = false
                    while (true) {
                        if (!host.isSafeToContinue()) return abort(PhonePlanStatus.INTERRUPTED, "步骤 $stepNo 等待期间中断")
                        frameCurrent = false
                        val (obs, _) = ensureFreshFrame() ?: (null to null)
                        if (PhoneConditionEvaluator.evaluate(step.condition, obs) == ConditionCheck.MET) {
                            met = true
                            break
                        }
                        if (clockMs() >= waitEnd) break
                        host.delayMs(step.pollMs)
                    }
                    if (!met) return abort(PhonePlanStatus.TIMED_OUT, "步骤 $stepNo 等待条件超时")
                    receipts += "$stepNo. 条件已满足"
                }

                is PhonePlanStep.AssertCondition -> {
                    val (obs, _) = ensureFreshFrame()
                        ?: return abort(PhonePlanStatus.CONDITION_NOT_MET, "步骤 $stepNo 无法观测界面以断言状态")
                    if (PhoneConditionEvaluator.evaluate(step.condition, obs) != ConditionCheck.MET) {
                        val hint = step.message.ifBlank { "界面状态未满足断言" }
                        return abort(PhonePlanStatus.CONDITION_NOT_MET, "步骤 $stepNo 断言失败：$hint")
                    }
                    receipts += "$stepNo. 状态断言通过"
                }

                is PhonePlanStep.DismissPopup -> {
                    var dismissedCount = 0
                    repeat(step.maxAttempts.coerceIn(1, 3)) {
                        val (obs, sz) = ensureFreshFrame() ?: return@repeat
                        val dismissed = host.dismissPopup(obs, sz.second) ?: return@repeat
                        dismissedCount++
                        frameCurrent = false
                        host.delayMs(320L)
                        val (afterObs, _) = host.observe().also { currentObs = it.first; if (it.second != null) currentSize = it.second }
                        frameCurrent = afterObs != null && currentSize != null
                        recorded += PhoneSkillScriptCompiler.RecordedSkillStep(
                            action = PhoneAgentAction.Tap(0, 0, dismissed.id),
                            resolvedNode = dismissed,
                            before = obs,
                            after = afterObs,
                            localPopupDismissed = true,
                        )
                    }
                    receipts += if (dismissedCount > 0) "$stepNo. 自动关闭 $dismissedCount 个弹窗" else "$stepNo. 无可关闭弹窗"
                }
            }
            completed++
        }

        return PhonePlanResult(
            status = PhonePlanStatus.COMPLETED,
            completedSteps = completed,
            totalSteps = plan.steps.size,
            receipts = receipts,
            lastObservation = currentObs,
            recordedSteps = recorded,
        )
    }
}
