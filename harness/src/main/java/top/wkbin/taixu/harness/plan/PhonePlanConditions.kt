package top.wkbin.taixu.harness.plan

import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation

/**
 * 三值条件判定枚举：
 * 无可用观测时一律返回 [UNKNOWN]，绝不将"树为空/读树失败"误判为 [ConditionCheck.MET]。
 */
enum class ConditionCheck {
    MET,
    UNMET,
    UNKNOWN,
}

internal object PhoneSelectorMatcher {
    sealed interface MatchResult {
        data class Matched(val node: GuiNode) : MatchResult
        data object NotFound : MatchResult
        data class Ambiguous(val count: Int) : MatchResult
    }

    fun findMatches(selector: PhoneSelector, observation: ScreenObservation): List<GuiNode> {
        if (selector.isEmpty()) return emptyList()
        if (selector.index != null) {
            return observation.nodes.filter { !it.bounds.isEmpty && it.id == selector.index }
        }
        return observation.nodes.filter { node ->
            !node.bounds.isEmpty && matchesAttributes(selector, node)
        }
    }

    fun resolve(selector: PhoneSelector, observation: ScreenObservation): MatchResult {
        val matches = findMatches(selector, observation)
        if (matches.isEmpty()) return MatchResult.NotFound
        if (selector.nth > 0) {
            val picked = matches.getOrNull(selector.nth)
            return if (picked != null) MatchResult.Matched(picked) else MatchResult.NotFound
        }
        if (matches.size == 1) return MatchResult.Matched(matches.first())

        val actionable = matches.filter { it.clickable || it.editable }
        if (actionable.size == 1) return MatchResult.Matched(actionable.first())

        val sameAnchor = matches.all { node ->
            val first = matches.first()
            node.resourceId == first.resourceId &&
                node.text.trim() == first.text.trim() &&
                node.bounds == first.bounds
        }
        if (sameAnchor) return MatchResult.Matched(matches.first())

        return MatchResult.Ambiguous(matches.size)
    }

    private fun matchesAttributes(selector: PhoneSelector, node: GuiNode): Boolean {
        selector.text?.trim()?.takeIf { it.isNotEmpty() }?.let { expected ->
            if (!node.text.trim().equals(expected, ignoreCase = false) &&
                !node.contentDesc.trim().equals(expected, ignoreCase = false)
            ) {
                return false
            }
        }
        selector.textContains?.trim()?.takeIf { it.isNotEmpty() }?.let { substr ->
            val hitText = node.text.contains(substr, ignoreCase = true)
            val hitDesc = node.contentDesc.contains(substr, ignoreCase = true)
            if (!hitText && !hitDesc) return false
        }
        selector.contentDesc?.trim()?.takeIf { it.isNotEmpty() }?.let { desc ->
            if (!node.contentDesc.contains(desc, ignoreCase = true)) return false
        }
        selector.resourceId?.trim()?.takeIf { it.isNotEmpty() }?.let { res ->
            val actual = node.resourceId.trim()
            val shortActual = actual.substringAfterLast('/')
            val shortExpected = res.substringAfterLast('/')
            val matched = actual.equals(res, ignoreCase = false) ||
                (shortActual.isNotEmpty() && shortActual == shortExpected)
            if (!matched) return false
        }
        selector.className?.trim()?.takeIf { it.isNotEmpty() }?.let { cls ->
            val actual = node.className.trim()
            val shortActual = actual.substringAfterLast('.')
            val matched = actual.equals(cls, ignoreCase = true) ||
                shortActual.equals(cls, ignoreCase = true)
            if (!matched) return false
        }
        selector.clickable?.let { req -> if (node.clickable != req) return false }
        selector.editable?.let { req -> if (node.editable != req) return false }
        return true
    }
}

internal object PhoneConditionEvaluator {
    fun evaluate(condition: PhonePlanCondition, observation: ScreenObservation?): ConditionCheck {
        if (observation == null) return ConditionCheck.UNKNOWN
        return when (condition) {
            is PhonePlanCondition.NodePresent -> {
                if (PhoneSelectorMatcher.findMatches(condition.selector, observation).isNotEmpty()) {
                    ConditionCheck.MET
                } else {
                    ConditionCheck.UNMET
                }
            }
            is PhonePlanCondition.NodeGone -> {
                if (observation.nodes.isEmpty()) {
                    ConditionCheck.UNKNOWN
                } else if (PhoneSelectorMatcher.findMatches(condition.selector, observation).isEmpty()) {
                    ConditionCheck.MET
                } else {
                    ConditionCheck.UNMET
                }
            }
            is PhonePlanCondition.PackageIs -> {
                val pkg = observation.packageName.trim()
                when {
                    pkg.isEmpty() -> ConditionCheck.UNKNOWN
                    pkg.equals(condition.packageName.trim(), ignoreCase = true) -> ConditionCheck.MET
                    else -> ConditionCheck.UNMET
                }
            }
            is PhonePlanCondition.TextVisible -> {
                val target = condition.text.trim()
                if (target.isEmpty()) return ConditionCheck.UNKNOWN
                val hit = observation.nodes.any { node ->
                    !node.bounds.isEmpty && (
                        matchesText(node.text, target, condition.exact) ||
                            matchesText(node.contentDesc, target, condition.exact)
                        )
                }
                if (hit) ConditionCheck.MET else ConditionCheck.UNMET
            }
            is PhonePlanCondition.AllOf -> combineAll(condition.conditions, observation)
            is PhonePlanCondition.AnyOf -> combineAny(condition.conditions, observation)
            is PhonePlanCondition.Not -> when (evaluate(condition.condition, observation)) {
                ConditionCheck.MET -> ConditionCheck.UNMET
                ConditionCheck.UNMET -> ConditionCheck.MET
                ConditionCheck.UNKNOWN -> ConditionCheck.UNKNOWN
            }
        }
    }

    private fun combineAll(children: List<PhonePlanCondition>, observation: ScreenObservation): ConditionCheck {
        if (children.isEmpty()) return ConditionCheck.MET
        var sawUnknown = false
        for (child in children) {
            when (evaluate(child, observation)) {
                ConditionCheck.UNMET -> return ConditionCheck.UNMET
                ConditionCheck.UNKNOWN -> sawUnknown = true
                ConditionCheck.MET -> Unit
            }
        }
        return if (sawUnknown) ConditionCheck.UNKNOWN else ConditionCheck.MET
    }

    private fun combineAny(children: List<PhonePlanCondition>, observation: ScreenObservation): ConditionCheck {
        if (children.isEmpty()) return ConditionCheck.UNMET
        var sawUnknown = false
        for (child in children) {
            when (evaluate(child, observation)) {
                ConditionCheck.MET -> return ConditionCheck.MET
                ConditionCheck.UNKNOWN -> sawUnknown = true
                ConditionCheck.UNMET -> Unit
            }
        }
        return if (sawUnknown) ConditionCheck.UNKNOWN else ConditionCheck.UNMET
    }

    private fun matchesText(actual: String, target: String, exact: Boolean): Boolean {
        val trimmed = actual.trim()
        if (trimmed.isEmpty()) return false
        return if (exact) {
            trimmed == target
        } else {
            trimmed.contains(target, ignoreCase = true)
        }
    }
}
