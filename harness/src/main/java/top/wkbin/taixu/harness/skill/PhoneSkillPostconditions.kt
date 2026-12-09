package top.wkbin.taixu.harness.skill

import java.text.Normalizer
import top.wkbin.taixu.harness.PhoneAgentAction
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.GuiSafetyRules
import top.wkbin.taixu.runtime.gui.ScreenObservation

/**
 * 手机技能选择器的歧义安全投影与后置条件观测校验器（净室移植自 dsh-Go
 * `PhoneSkillPostconditions` & `PhoneSkillSelectorProjection`）。
 */
internal object PhoneSkillPostconditions {

    sealed interface SelectorMatch {
        data class Found(val node: GuiNode) : SelectorMatch
        data class Ambiguous(val candidates: List<GuiNode>) : SelectorMatch
        data object NotFound : SelectorMatch
    }

    fun mayBeClipped(selector: SkillSelector): Boolean =
        selector.allTextFields().any(::hasClippedEllipsis)

    fun hasClippedEllipsis(raw: String): Boolean {
        if ('…' in raw) return true
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return normalized.contains("%E2%80%A6", ignoreCase = true)
    }

    fun resolveSelector(
        selector: SkillSelector,
        observation: ScreenObservation,
    ): SelectorMatch {
        if (!selector.hasLiteralIdentity) return SelectorMatch.NotFound
        val expectedPkg = selector.packageName?.trim().orEmpty()
        if (expectedPkg.isNotEmpty() && observation.packageName.isNotBlank() &&
            !observation.packageName.equals(expectedPkg, ignoreCase = true)
        ) {
            return SelectorMatch.NotFound
        }

        val matches = observation.nodes.filter { node ->
            !node.bounds.isEmpty &&
                !isSecretNode(node) &&
                matchesNode(selector, node, observation.packageName)
        }
        return when (matches.size) {
            0 -> SelectorMatch.NotFound
            1 -> SelectorMatch.Found(matches.single())
            else -> SelectorMatch.Ambiguous(matches)
        }
    }

    /**
     * 为 [node] 投影能在 [observation] 上唯一解析的最小字面定位器：
     * - 自动剔除含截断省略号 `…`、密码/验证码控件、高危确认词与短数字噪音的字段；
     * - 逐一探测组合并在当帧验证 `resolveSelector(...) is Found` 且严格指回目标节点自身。
     */
    fun projectSelector(
        node: GuiNode,
        observation: ScreenObservation,
    ): SkillSelector? {
        if (isSecretNode(node)) return null
        val label = node.text.ifBlank { node.contentDesc }
        if (GuiSafetyRules.detectSensitiveConfirmWord(label, node.resourceId) != null) return null

        val rawRes = node.resourceId.trim().takeIf { it.isNotBlank() && !hasClippedEllipsis(it) }
        val rawText = node.text.trim().takeIf {
            it.isNotBlank() && !hasClippedEllipsis(it) && !PhoneSkillSanitizer.containsSecretFieldReference(it)
        }
        val rawDesc = node.contentDesc.trim().takeIf {
            it.isNotBlank() && !hasClippedEllipsis(it) && !PhoneSkillSanitizer.containsSecretFieldReference(it)
        }
        val pkg = node.packageName.ifBlank { observation.packageName }.trim().ifBlank { null }
        val cls = node.className.substringAfterLast('.').trim().ifBlank { null }

        // 按最稳定标识优先级尝试：id > text > desc > 组合
        val candidates = listOf(
            SkillSelector(resourceId = rawRes, className = cls, packageName = pkg),
            SkillSelector(text = rawText, className = cls, packageName = pkg),
            SkillSelector(contentDesc = rawDesc, className = cls, packageName = pkg),
            SkillSelector(text = rawText, resourceId = rawRes, className = cls, packageName = pkg),
            SkillSelector(contentDesc = rawDesc, resourceId = rawRes, className = cls, packageName = pkg),
            SkillSelector(text = rawText, contentDesc = rawDesc, resourceId = rawRes, className = cls, packageName = pkg),
        ).filter { it.hasLiteralIdentity }.distinct()

        for (candidate in candidates) {
            val match = resolveSelector(candidate, observation)
            if (match is SelectorMatch.Found && match.node.id == node.id) {
                return candidate
            }
        }
        return null
    }

    fun screenFingerprint(observation: ScreenObservation): String = buildString {
        append(observation.packageName).append('|').append(observation.activityName)
        for (node in observation.nodes) {
            if (isSecretNode(node)) continue
            append(';')
            append(node.resourceId.substringAfterLast('/')).append(':')
            append(node.text).append(':')
            append(node.contentDesc).append(':')
            append(if (node.editable) 'E' else if (node.clickable) 'C' else '_')
        }
    }

    fun checkCondition(
        condition: SkillPostcondition,
        after: ScreenObservation,
        before: ScreenObservation?,
    ): Boolean = when (condition) {
        is SkillPostcondition.AppForeground ->
            after.packageName.equals(condition.packageName, ignoreCase = true)
        is SkillPostcondition.NodeExists ->
            resolveSelector(condition.selector, after) is SelectorMatch.Found
        is SkillPostcondition.NodeGone ->
            resolveSelector(condition.selector, after) is SelectorMatch.NotFound
        is SkillPostcondition.TextEquals -> {
            val found = resolveSelector(condition.selector, after) as? SelectorMatch.Found
            found?.node?.text == condition.expectedText
        }
        SkillPostcondition.ScreenChanged ->
            before != null && screenFingerprint(after) != screenFingerprint(before)
        is SkillPostcondition.AllOf ->
            condition.conditions.all { checkCondition(it, after, before) }
        is SkillPostcondition.AnyOf ->
            condition.conditions.any { checkCondition(it, after, before) }
    }

    fun observePostcondition(
        action: PhoneAgentAction,
        targetNode: GuiNode?,
        before: ScreenObservation?,
        after: ScreenObservation?,
    ): SkillPostcondition? {
        if (after == null) return null
        val topTitles = GuiSafetyRules.extractTopTitles(after.nodes, screenHeight = 2400)
        if (GuiSafetyRules.isProtectedPage(after.packageName, topTitles)) return null
        if (after.nodes.any(::isSecretNode)) return null

        if (action is PhoneAgentAction.Launch && after.packageName.isNotBlank()) {
            return SkillPostcondition.AppForeground(after.packageName)
        }
        if (action is PhoneAgentAction.Type && targetNode != null) {
            val projected = projectSelector(targetNode, after)
            if (projected != null) {
                val found = resolveSelector(projected, after) as? SelectorMatch.Found
                if (found?.node?.text == action.text && action.text.isNotBlank()) {
                    return SkillPostcondition.TextEquals(projected, action.text)
                }
            }
        }
        if (before != null) {
            for (node in after.nodes) {
                if (node.editable || isSecretNode(node)) continue
                val sel = projectSelector(node, after) ?: continue
                if (resolveSelector(sel, before) is SelectorMatch.NotFound) {
                    return SkillPostcondition.NodeExists(sel)
                }
            }
            if (after.packageName.isNotBlank() && !after.packageName.equals(before.packageName, ignoreCase = true)) {
                return SkillPostcondition.AppForeground(after.packageName)
            }
            if (screenFingerprint(after) != screenFingerprint(before)) {
                return SkillPostcondition.ScreenChanged
            }
        } else if (after.packageName.isNotBlank()) {
            return SkillPostcondition.AppForeground(after.packageName)
        }
        return null
    }

    private fun isSecretNode(node: GuiNode): Boolean =
        GuiSafetyRules.isSecretField(
            label = node.text.ifBlank { node.contentDesc },
            resourceId = node.resourceId,
            className = node.className,
        )

    private fun matchesNode(
        selector: SkillSelector,
        node: GuiNode,
        observationPackage: String,
    ): Boolean {
        val expectedPkg = selector.packageName?.trim().orEmpty()
        val nodePkg = node.packageName.ifBlank { observationPackage }.trim()
        if (expectedPkg.isNotEmpty() && nodePkg.isNotEmpty() && !nodePkg.equals(expectedPkg, ignoreCase = true)) {
            return false
        }
        val expectedText = selector.text?.trim()
        if (!expectedText.isNullOrEmpty() && node.text.trim() != expectedText) return false

        val expectedDesc = selector.contentDesc?.trim()
        if (!expectedDesc.isNullOrEmpty() && node.contentDesc.trim() != expectedDesc) return false

        val expectedRes = selector.resourceId?.trim()
        if (!expectedRes.isNullOrEmpty() && !resourceIdMatches(expectedRes, node.resourceId)) return false

        val expectedClass = selector.className?.trim()
        if (!expectedClass.isNullOrEmpty()) {
            val simpleActual = node.className.substringAfterLast('.')
            if (simpleActual.isNotBlank() && !simpleActual.equals(expectedClass.substringAfterLast('.'), ignoreCase = true)) {
                return false
            }
        }
        return true
    }

    private fun resourceIdMatches(expected: String, actual: String): Boolean {
        val normActual = actual.trim()
        if (normActual == expected) return true
        return ':' !in expected && normActual.substringAfterLast('/') == expected
    }
}
