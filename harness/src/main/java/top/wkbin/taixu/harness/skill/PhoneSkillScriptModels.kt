package top.wkbin.taixu.harness.skill

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 可复用确定性手机技能脚本模型（净室移植自 dsh-Go `PhoneSkillScript`）。
 *
 * - 只允许字面量控件定位器（`text` / `contentDesc` / `resourceId`），绝不固化易失效的屏幕编号或裸像素坐标；
 * - 所有输入文本一律绑定为显式参数，严禁落盘具体用户输入；
 * - 每一步必须附带可机检的后置条件，并在回放时按参数严格绑定生成可执行计划。
 */
@Serializable
data class SkillSelector(
    val text: String? = null,
    val contentDesc: String? = null,
    val resourceId: String? = null,
    val className: String? = null,
    val packageName: String? = null,
) {
    val hasLiteralIdentity: Boolean
        get() = !text.isNullOrBlank() || !contentDesc.isNullOrBlank() || !resourceId.isNullOrBlank()

    fun allTextFields(): List<String> = listOfNotNull(text, contentDesc, resourceId)

    fun describe(): String = listOfNotNull(
        text?.takeIf { it.isNotBlank() }?.let { "text=\"$it\"" },
        contentDesc?.takeIf { it.isNotBlank() }?.let { "desc=\"$it\"" },
        resourceId?.takeIf { it.isNotBlank() }?.let { "id=${it.substringAfterLast('/')}" },
    ).joinToString(" ").ifBlank { "<selector>" }
}

@Serializable
sealed interface SkillPostcondition {
    @Serializable
    @SerialName("app")
    data class AppForeground(val packageName: String) : SkillPostcondition

    @Serializable
    @SerialName("exists")
    data class NodeExists(val selector: SkillSelector) : SkillPostcondition

    @Serializable
    @SerialName("gone")
    data class NodeGone(val selector: SkillSelector) : SkillPostcondition

    @Serializable
    @SerialName("text_equals")
    data class TextEquals(val selector: SkillSelector, val expectedText: String) : SkillPostcondition

    @Serializable
    @SerialName("changed")
    data object ScreenChanged : SkillPostcondition

    @Serializable
    @SerialName("all_of")
    data class AllOf(val conditions: List<SkillPostcondition>) : SkillPostcondition

    @Serializable
    @SerialName("any_of")
    data class AnyOf(val conditions: List<SkillPostcondition>) : SkillPostcondition
}

@Serializable
sealed interface SkillStepAction {
    @Serializable
    @SerialName("launch")
    data class Launch(val packageName: String) : SkillStepAction

    @Serializable
    @SerialName("tap")
    data class Tap(
        val selector: SkillSelector,
        val longPress: Boolean = false,
        val doubleTap: Boolean = false,
    ) : SkillStepAction

    @Serializable
    @SerialName("type_text")
    data class TypeText(
        val selector: SkillSelector? = null,
        val paramName: String,
    ) : SkillStepAction

    @Serializable
    @SerialName("key")
    data class Key(val key: String) : SkillStepAction

    @Serializable
    @SerialName("swipe")
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : SkillStepAction

    @Serializable
    @SerialName("wait")
    data class Wait(val durationMs: Long) : SkillStepAction
}

@Serializable
data class SkillScriptParameter(
    val name: String,
    val label: String = "",
)

@Serializable
data class SkillScriptStep(
    val action: SkillStepAction,
    val expect: SkillPostcondition,
    val optional: Boolean = false,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 4_000L
    }
}

@Serializable
data class SkillAppFingerprint(
    val packageName: String,
    val versionCode: Long? = null,
)

data class BoundSkillStep(
    val action: SkillStepAction,
    val boundText: String? = null,
    val expect: SkillPostcondition,
    val optional: Boolean,
    val timeoutMs: Long,
)

data class BoundPhonePlan(
    val skillName: String,
    val revision: Int,
    val steps: List<BoundSkillStep>,
)

@Serializable
data class PhoneSkillScript(
    val version: Int = CURRENT_VERSION,
    val revision: Int = 1,
    val parameters: List<SkillScriptParameter> = emptyList(),
    val steps: List<SkillScriptStep>,
    val apps: List<SkillAppFingerprint> = emptyList(),
) {
    fun validate() {
        require(version == CURRENT_VERSION) { "Unsupported script version: $version" }
        require(revision >= 1) { "Invalid script revision: $revision" }
        require(steps.size in 1..MAX_STEPS) { "Invalid script step count: ${steps.size}" }

        val declared = parameters.map { it.name }.toSet()
        require(declared.size == parameters.size) { "Duplicate script parameter names" }
        require(declared.all { PARAM_NAME_REGEX.matches(it) }) { "Invalid parameter name" }

        val usedParams = linkedSetOf<String>()
        for (step in steps) {
            require(step.timeoutMs in 200L..MAX_STEP_TIMEOUT_MS) { "Invalid step timeout: ${step.timeoutMs}" }
            when (val action = step.action) {
                is SkillStepAction.Launch -> require(action.packageName.isNotBlank()) { "Launch package blank" }
                is SkillStepAction.Tap -> {
                    require(action.selector.hasLiteralIdentity) { "Tap selector must have literal identity" }
                    validateSelector(action.selector)
                }
                is SkillStepAction.TypeText -> {
                    require(action.paramName in declared) { "Unknown script parameter: ${action.paramName}" }
                    usedParams += action.paramName
                    action.selector?.let {
                        require(it.hasLiteralIdentity) { "TypeText selector must have literal identity" }
                        validateSelector(it)
                    }
                }
                is SkillStepAction.Key -> require(action.key in SUPPORTED_KEYS) { "Unsupported key: ${action.key}" }
                is SkillStepAction.Swipe -> {
                    require(action.x1 in 0..1000 && action.y1 in 0..1000 && action.x2 in 0..1000 && action.y2 in 0..1000) {
                        "Swipe coordinates out of 0..1000 range"
                    }
                }
                is SkillStepAction.Wait -> require(action.durationMs in 50L..MAX_WAIT_MS) { "Invalid wait duration" }
            }
            validateCondition(step.expect)
        }
        require(usedParams == declared) { "Unused script parameters present" }
        require(apps.map { it.packageName }.distinct().size == apps.size) { "Duplicate app fingerprints" }
        require(JSON.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT_BYTES) {
            "Script exceeds $MAX_SCRIPT_BYTES bytes limit"
        }
    }

    fun renameParameter(oldName: String, newName: String): PhoneSkillScript {
        require(PARAM_NAME_REGEX.matches(newName)) { "Invalid script parameter name: $newName" }
        require(parameters.any { it.name == oldName }) { "Script parameter does not exist: $oldName" }
        require(parameters.none { it.name != oldName && it.name == newName }) {
            "Script parameter name already used: $newName"
        }
        if (oldName == newName) return this
        val nextParams = parameters.map { if (it.name == oldName) it.copy(name = newName) else it }
        val nextSteps = steps.map { step ->
            val act = step.action
            if (act is SkillStepAction.TypeText && act.paramName == oldName) {
                step.copy(action = act.copy(paramName = newName))
            } else {
                step
            }
        }
        return copy(parameters = nextParams, steps = nextSteps).also { it.validate() }
    }

    fun bind(skillName: String, values: Map<String, String>): BoundPhonePlan {
        validate()
        val expectedKeys = parameters.map { it.name }.toSet()
        require(values.keys == expectedKeys) {
            "Script parameter mismatch: expected=$expectedKeys actual=${values.keys}"
        }
        val boundSteps = steps.map { step ->
            val boundText = (step.action as? SkillStepAction.TypeText)?.let { values.getValue(it.paramName) }
            BoundSkillStep(
                action = step.action,
                boundText = boundText,
                expect = step.expect,
                optional = step.optional,
                timeoutMs = step.timeoutMs,
            )
        }
        return BoundPhonePlan(skillName = skillName, revision = revision, steps = boundSteps)
    }

    private fun validateSelector(selector: SkillSelector) {
        selector.allTextFields().forEach { literal ->
            require(!PhoneSkillSanitizer.containsSecretFieldReference(literal)) {
                "Selector literal mentions secret keyword"
            }
        }
    }

    private fun validateCondition(condition: SkillPostcondition, depth: Int = 0) {
        require(depth <= MAX_CONDITION_DEPTH) { "Postcondition nested too deeply" }
        when (condition) {
            is SkillPostcondition.AppForeground -> require(condition.packageName.isNotBlank()) { "App package blank" }
            is SkillPostcondition.NodeExists -> {
                require(condition.selector.hasLiteralIdentity) { "NodeExists selector needs literal identity" }
                validateSelector(condition.selector)
            }
            is SkillPostcondition.NodeGone -> {
                require(condition.selector.hasLiteralIdentity) { "NodeGone selector needs literal identity" }
                validateSelector(condition.selector)
            }
            is SkillPostcondition.TextEquals -> {
                require(condition.selector.hasLiteralIdentity) { "TextEquals selector needs literal identity" }
                validateSelector(condition.selector)
                require(!PhoneSkillSanitizer.containsSecretFieldReference(condition.expectedText)) {
                    "Postcondition expected text mentions secret keyword"
                }
            }
            SkillPostcondition.ScreenChanged -> Unit
            is SkillPostcondition.AllOf -> {
                require(condition.conditions.isNotEmpty()) { "AllOf cannot be empty" }
                condition.conditions.forEach { validateCondition(it, depth + 1) }
            }
            is SkillPostcondition.AnyOf -> {
                require(condition.conditions.isNotEmpty()) { "AnyOf cannot be empty" }
                condition.conditions.forEach { validateCondition(it, depth + 1) }
            }
        }
    }

    companion object {
        const val CURRENT_VERSION = 1
        const val MAX_STEPS = 30
        const val MAX_SCRIPT_BYTES = 65_536
        const val MAX_WAIT_MS = 15_000L
        const val MAX_STEP_TIMEOUT_MS = 30_000L
        private const val MAX_CONDITION_DEPTH = 6
        private val PARAM_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]{0,31}$")
        private val SUPPORTED_KEYS = setOf("back", "home")
        val JSON = Json { ignoreUnknownKeys = true; prettyPrint = true }
    }
}
