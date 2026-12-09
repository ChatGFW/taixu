package top.wkbin.taixu.harness.skill

import top.wkbin.taixu.harness.PhoneAgentAction
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation

/**
 * 确定性手机技能脚本编译器（净室移植自 dsh-Go `PhoneSkillScriptCompiler`）。
 *
 * 将一次干净完整的探索运行轨迹（含每步前后 UI 观测与解析到的目标节点）编译为
 * 无用户私密明文残留、带唯一字面选择器与可验证后置条件的 [PhoneSkillScript]。
 */
internal object PhoneSkillScriptCompiler {

    data class RecordedSkillStep(
        val action: PhoneAgentAction,
        val resolvedNode: GuiNode? = null,
        val before: ScreenObservation? = null,
        val after: ScreenObservation? = null,
        val localPopupDismissed: Boolean = false,
        val succeeded: Boolean = true,
    )

    enum class CompileRejectReason {
        EMPTY_TRACE,
        NOT_CLEAN_RUN,
        UNSUCCESSFUL_STEP,
        SECRET_ACTION_PRESENT,
        MISSING_LITERAL_SELECTOR,
        MISSING_POSTCONDITION,
        PRIVATE_LITERAL_LEAK,
        STEP_LIMIT_EXCEEDED,
        INVALID_SCRIPT,
    }

    sealed interface CompileResult {
        data class Ready(val script: PhoneSkillScript) : CompileResult
        data class Rejected(val reason: CompileRejectReason, val detail: String) : CompileResult
    }

    fun compile(
        steps: List<RecordedSkillStep>,
        cleanRun: Boolean,
        appPackages: List<String> = emptyList(),
    ): CompileResult {
        if (!cleanRun) {
            return CompileResult.Rejected(CompileRejectReason.NOT_CLEAN_RUN, "包含人工接管或中断步骤，不可编译")
        }
        if (steps.isEmpty()) {
            return CompileResult.Rejected(CompileRejectReason.EMPTY_TRACE, "轨迹为空")
        }
        val executable = steps.filterNot { it.action is PhoneAgentAction.Note || it.action is PhoneAgentAction.Finish }
        if (executable.isEmpty()) {
            return CompileResult.Rejected(CompileRejectReason.EMPTY_TRACE, "无可执行物理步骤")
        }
        if (executable.size > PhoneSkillScript.MAX_STEPS) {
            return CompileResult.Rejected(CompileRejectReason.STEP_LIMIT_EXCEEDED, "步骤数超过 ${PhoneSkillScript.MAX_STEPS}")
        }
        if (executable.any { !it.succeeded }) {
            return CompileResult.Rejected(CompileRejectReason.UNSUCCESSFUL_STEP, "存在失败步骤，禁止生成确定性脚本")
        }
        if (executable.any { it.action is PhoneAgentAction.TypeSecret || it.action is PhoneAgentAction.TakeOver }) {
            return CompileResult.Rejected(CompileRejectReason.SECRET_ACTION_PRESENT, "含秘密凭据或接管动作，不生成脚本")
        }

        // 1. 提取输入文本参数与私密令牌表
        val params = mutableListOf<SkillScriptParameter>()
        val textToParam = linkedMapOf<String, String>()
        val privateTokens = linkedSetOf<String>()
        for (recorded in executable) {
            val typeAction = recorded.action as? PhoneAgentAction.Type ?: continue
            val rawText = typeAction.text
            if (rawText.trim().length >= 2) {
                privateTokens += rawText.trim().lowercase()
            }
            if (rawText !in textToParam) {
                val paramName = "input_${params.size + 1}"
                val label = inferParamLabel(recorded.resolvedNode)
                params += SkillScriptParameter(name = paramName, label = label)
                textToParam[rawText] = paramName
            }
        }

        // 2. 逐歩编译动作、字面选择器及隐私洗脱后的后置条件
        val compiledSteps = ArrayList<SkillScriptStep>(executable.size)
        val observedApps = linkedSetOf<String>()
        appPackages.map { it.trim() }.filter { it.isNotEmpty() }.forEach { observedApps += it }

        for ((index, recorded) in executable.withIndex()) {
            recorded.before?.packageName?.takeIf { it.isNotBlank() }?.let { observedApps += it }
            recorded.after?.packageName?.takeIf { it.isNotBlank() }?.let { observedApps += it }

            val actionResult = compileAction(recorded, textToParam, privateTokens)
                ?: return CompileResult.Rejected(
                    CompileRejectReason.MISSING_LITERAL_SELECTOR,
                    "第 ${index + 1} 步缺少可唯一复现的字面控件选择器",
                )
            if (actionResult.leakedPrivate) {
                return CompileResult.Rejected(
                    CompileRejectReason.PRIVATE_LITERAL_LEAK,
                    "第 ${index + 1} 步选择器包含用户输入私密文本且剥离后不再唯一",
                )
            }

            val rawCondition = resolveInitialPostcondition(recorded)
                ?: return CompileResult.Rejected(
                    CompileRejectReason.MISSING_POSTCONDITION,
                    "第 ${index + 1} 步缺少可观测的后置状态变化",
                )
            val safeCondition = sanitizeCondition(rawCondition, recorded, privateTokens)

            compiledSteps += SkillScriptStep(
                action = actionResult.action!!,
                expect = safeCondition,
                optional = recorded.localPopupDismissed,
                timeoutMs = when (recorded.action) {
                    is PhoneAgentAction.Launch -> 6_000L
                    is PhoneAgentAction.Wait -> (recorded.action.durationMs + 2_000L).coerceAtMost(15_000L)
                    else -> SkillScriptStep.DEFAULT_TIMEOUT_MS
                },
            )
        }

        val apps = observedApps.map { SkillAppFingerprint(packageName = it) }
        val script = PhoneSkillScript(
            version = PhoneSkillScript.CURRENT_VERSION,
            revision = 1,
            parameters = params,
            steps = compiledSteps,
            apps = apps,
        )
        return runCatching { script.validate() }.fold(
            onSuccess = { CompileResult.Ready(script) },
            onFailure = { CompileResult.Rejected(CompileRejectReason.INVALID_SCRIPT, it.message ?: "脚本校验未通过") },
        )
    }

    private data class CompiledActionOutcome(
        val action: SkillStepAction? = null,
        val leakedPrivate: Boolean = false,
    )

    private fun compileAction(
        recorded: RecordedSkillStep,
        textToParam: Map<String, String>,
        privateTokens: Set<String>,
    ): CompiledActionOutcome? {
        fun projectAndScrub(): Pair<SkillSelector?, Boolean> {
            val before = recorded.before ?: return null to false
            val node = recorded.resolvedNode ?: return null to false
            val projected = PhoneSkillPostconditions.projectSelector(node, before) ?: return null to false
            return scrubSelector(projected, node, before, privateTokens)
        }

        return when (val act = recorded.action) {
            is PhoneAgentAction.Launch -> CompiledActionOutcome(SkillStepAction.Launch(act.app.trim()))
            is PhoneAgentAction.Tap, is PhoneAgentAction.DoubleTap, is PhoneAgentAction.LongPress -> {
                val (sel, leaked) = projectAndScrub()
                if (leaked) return CompiledActionOutcome(leakedPrivate = true)
                val selector = sel ?: return null
                CompiledActionOutcome(
                    SkillStepAction.Tap(
                        selector = selector,
                        longPress = act is PhoneAgentAction.LongPress,
                        doubleTap = act is PhoneAgentAction.DoubleTap,
                    ),
                )
            }
            is PhoneAgentAction.Type -> {
                val paramName = textToParam.getValue(act.text)
                val selector = if (recorded.resolvedNode != null && recorded.before != null) {
                    val (sel, leaked) = projectAndScrub()
                    if (leaked) return CompiledActionOutcome(leakedPrivate = true)
                    sel ?: return null
                } else {
                    null
                }
                CompiledActionOutcome(SkillStepAction.TypeText(selector = selector, paramName = paramName))
            }
            is PhoneAgentAction.Swipe -> CompiledActionOutcome(SkillStepAction.Swipe(act.x1, act.y1, act.x2, act.y2))
            PhoneAgentAction.Back -> CompiledActionOutcome(SkillStepAction.Key("back"))
            PhoneAgentAction.Home -> CompiledActionOutcome(SkillStepAction.Key("home"))
            is PhoneAgentAction.Wait -> CompiledActionOutcome(SkillStepAction.Wait(act.durationMs.coerceIn(50L, 15_000L)))
            else -> null
        }
    }

    private fun resolveInitialPostcondition(recorded: RecordedSkillStep): SkillPostcondition? {
        PhoneSkillPostconditions.observePostcondition(
            action = recorded.action,
            targetNode = recorded.resolvedNode,
            before = recorded.before,
            after = recorded.after,
        )?.let { return it }

        return when (val act = recorded.action) {
            is PhoneAgentAction.Launch -> {
                val pkg = recorded.after?.packageName?.takeIf { it.isNotBlank() } ?: act.app.trim()
                if (pkg.contains('.')) SkillPostcondition.AppForeground(pkg) else null
            }
            is PhoneAgentAction.Wait -> SkillPostcondition.ScreenChanged
            else -> null
        }
    }

    private fun scrubSelector(
        selector: SkillSelector,
        node: GuiNode,
        observation: ScreenObservation,
        privateTokens: Set<String>,
    ): Pair<SkillSelector?, Boolean> {
        fun echoesPrivate(value: String?): Boolean {
            if (value.isNullOrBlank()) return false
            val lower = value.trim().lowercase()
            return privateTokens.any { token -> lower.contains(token) } ||
                PhoneSkillSanitizer.containsSecretFieldReference(value)
        }
        val textLeaks = echoesPrivate(selector.text)
        val descLeaks = echoesPrivate(selector.contentDesc)
        val idLeaks = echoesPrivate(selector.resourceId)
        if (!textLeaks && !descLeaks && !idLeaks) return selector to false

        val scrubbed = selector.copy(
            text = selector.text.takeUnless { textLeaks },
            contentDesc = selector.contentDesc.takeUnless { descLeaks },
            resourceId = selector.resourceId.takeUnless { idLeaks },
        )
        if (!scrubbed.hasLiteralIdentity) return null to true
        val verified = PhoneSkillPostconditions.resolveSelector(scrubbed, observation)
        return if (verified is PhoneSkillPostconditions.SelectorMatch.Found && verified.node.id == node.id) {
            scrubbed to false
        } else {
            null to true
        }
    }

    private fun sanitizeCondition(
        condition: SkillPostcondition,
        recorded: RecordedSkillStep,
        privateTokens: Set<String>,
    ): SkillPostcondition {
        fun hasPrivateText(value: String?): Boolean {
            if (value.isNullOrBlank()) return false
            val lower = value.trim().lowercase()
            return privateTokens.any { lower.contains(it) } ||
                PhoneSkillSanitizer.containsSecretFieldReference(value)
        }
        val fallback: SkillPostcondition = recorded.after?.packageName
            ?.takeIf { pkg ->
                pkg.isNotBlank() && recorded.before?.packageName?.equals(pkg, ignoreCase = true) == false
            }
            ?.let(SkillPostcondition::AppForeground)
            ?: SkillPostcondition.ScreenChanged

        return when (condition) {
            is SkillPostcondition.TextEquals ->
                if (hasPrivateText(condition.expectedText) || condition.selector.allTextFields().any(::hasPrivateText)) {
                    fallback
                } else {
                    condition
                }
            is SkillPostcondition.NodeExists ->
                if (condition.selector.allTextFields().any(::hasPrivateText)) fallback else condition
            is SkillPostcondition.NodeGone ->
                if (condition.selector.allTextFields().any(::hasPrivateText)) fallback else condition
            is SkillPostcondition.AllOf ->
                SkillPostcondition.AllOf(condition.conditions.map { sanitizeCondition(it, recorded, privateTokens) })
            is SkillPostcondition.AnyOf ->
                SkillPostcondition.AnyOf(condition.conditions.map { sanitizeCondition(it, recorded, privateTokens) })
            else -> condition
        }
    }

    private fun inferParamLabel(node: GuiNode?): String =
        node?.contentDesc?.trim()?.takeIf { it.isNotBlank() }
            ?: node?.text?.trim()?.takeIf { it.isNotBlank() }
            ?: node?.resourceId?.substringAfterLast('/')?.trim()?.takeIf { it.isNotBlank() }
            ?: "输入项"
}
