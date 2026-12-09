package top.wkbin.taixu.harness.plan

import top.wkbin.taixu.harness.skill.PhoneSkillScriptCompiler
import top.wkbin.taixu.runtime.gui.ScreenObservation

/**
 * 多步条件计划（PhonePlan）结构化选择器与 DSL 模型（借鉴 dsh-Go `PhonePlan`）：
 * 允许手机操作模型单轮下发最多 8 步含条件等待与状态断言的微计划，由端侧解释器串行校验执行。
 */
data class PhoneSelector(
    val index: Int? = null,
    val text: String? = null,
    val textContains: String? = null,
    val contentDesc: String? = null,
    val resourceId: String? = null,
    val className: String? = null,
    val clickable: Boolean? = null,
    val editable: Boolean? = null,
    val nth: Int = 0,
) {
    fun isEmpty(): Boolean =
        index == null &&
            text.isNullOrBlank() &&
            textContains.isNullOrBlank() &&
            contentDesc.isNullOrBlank() &&
            resourceId.isNullOrBlank() &&
            className.isNullOrBlank() &&
            clickable == null &&
            editable == null

    fun describe(): String = buildList {
        index?.let { add("index=$it") }
        text?.takeIf { it.isNotBlank() }?.let { add("text=\"$it\"") }
        textContains?.takeIf { it.isNotBlank() }?.let { add("text_contains=\"$it\"") }
        contentDesc?.takeIf { it.isNotBlank() }?.let { add("desc=\"$it\"") }
        resourceId?.takeIf { it.isNotBlank() }?.let { add("id=\"$it\"") }
        className?.takeIf { it.isNotBlank() }?.let { add("class=\"$it\"") }
        clickable?.let { add("clickable=$it") }
        editable?.let { add("editable=$it") }
        if (nth > 0) add("nth=$nth")
    }.joinToString(", ").ifEmpty { "<empty>" }
}

sealed interface PhonePlanCondition {
    data class NodePresent(val selector: PhoneSelector) : PhonePlanCondition
    data class NodeGone(val selector: PhoneSelector) : PhonePlanCondition
    data class PackageIs(val packageName: String) : PhonePlanCondition
    data class TextVisible(val text: String, val exact: Boolean = false) : PhonePlanCondition
    data class AllOf(val conditions: List<PhonePlanCondition>) : PhonePlanCondition
    data class AnyOf(val conditions: List<PhonePlanCondition>) : PhonePlanCondition
    data class Not(val condition: PhonePlanCondition) : PhonePlanCondition
}

sealed interface PhonePlanStep {
    data class TapTarget(
        val selector: PhoneSelector,
        val doubleTap: Boolean = false,
        val longPress: Boolean = false,
    ) : PhonePlanStep

    data class TypeTarget(
        val selector: PhoneSelector? = null,
        val text: String,
    ) : PhonePlanStep

    data class TypeSecretTarget(
        val selector: PhoneSelector? = null,
        val secretId: String,
    ) : PhonePlanStep

    data class SwipeAction(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
    ) : PhonePlanStep

    data class PressKey(val key: String) : PhonePlanStep

    data class LaunchApp(val app: String) : PhonePlanStep

    data class WaitFor(
        val condition: PhonePlanCondition,
        val timeoutMs: Long = 3_500L,
        val pollMs: Long = 250L,
    ) : PhonePlanStep

    data class AssertCondition(
        val condition: PhonePlanCondition,
        val message: String = "",
    ) : PhonePlanStep

    data class DismissPopup(val maxAttempts: Int = 1) : PhonePlanStep
}

data class PhonePlan(
    val steps: List<PhonePlanStep>,
    val warnings: List<String> = emptyList(),
)

enum class PhonePlanStatus {
    COMPLETED,
    TARGET_NOT_FOUND,
    TARGET_AMBIGUOUS,
    CONDITION_NOT_MET,
    ACTION_FAILED,
    TIMED_OUT,
    INTERRUPTED,
    SAFETY_BLOCKED,
}

internal data class PhonePlanResult(
    val status: PhonePlanStatus,
    val completedSteps: Int,
    val totalSteps: Int,
    val receipts: List<String>,
    val failureReason: String? = null,
    val lastObservation: ScreenObservation? = null,
    val recordedSteps: List<PhoneSkillScriptCompiler.RecordedSkillStep> = emptyList(),
)
