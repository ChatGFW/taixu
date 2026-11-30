package top.wkbin.taixu.harness.skill

import kotlinx.serialization.Serializable

/**
 * 手机操控技能全生命周期状态机与校验脱敏（纯 Kotlin，可直接在 JVM 单测）。
 *
 * 将手机操作沉淀为结构化的 5 节自然语言技能卡（而非脆性坐标宏）：
 * `DRAFT -> TRIAL -> TRUSTED -> DISABLED`，支持双层敏感词/PII 脱敏、
 * 3 次可评价窗口内 2 次失败自动停用与归档恢复。
 */
@Serializable
enum class PhoneSkillState {
    DRAFT,
    TRIAL,
    TRUSTED,
    DISABLED,
}

@Serializable
enum class PhoneSkillOutcome {
    /** 归属明确且任务完成。 */
    OK,

    /** 技能步骤不灵 / 执行未达成目标。 */
    MISS,

    /** 网络/额度/模型故障等非技能自身问题，不计入失败窗口。 */
    VOID,
}

@Serializable
enum class PhoneSkillDisableReason {
    MANUAL,
    MISSES,
}

@Serializable
data class PhoneSkillRecord(
    val name: String,
    val displayName: String,
    val description: String,
    val whenToUse: String,
    val apps: List<String> = emptyList(),
    val state: PhoneSkillState = PhoneSkillState.DRAFT,
    val disableReason: PhoneSkillDisableReason? = null,
    val successCount: Int = 0,
    val missCount: Int = 0,
    val voidCount: Int = 0,
    val recentOutcomes: List<PhoneSkillOutcome> = emptyList(),
    val updatedAtMs: Long = 0L,
    val learnedFrom: String? = null,
)

object PhoneSkillSanitizer {
    private val SECRET_KEYWORDS = listOf(
        "password",
        "passcode",
        "pin码",
        "支付密码",
        "交易密码",
        "验证码",
        "动态码",
        "cvv",
        "cvc",
        "otp",
    )
    private val URL_REGEX = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val QUOTED_REGEX = Regex("([\"“「])([^\"”」\\n]{1,64})([\"”」])")
    private val AMOUNT_REGEX = Regex("(?:¥|\\$|￥)\\s*\\d+(?:\\.\\d+)?")
    private val DIGIT_GROUP_REGEX = Regex("\\b\\d{4,}\\b")

    fun containsSecretFieldReference(text: String): Boolean =
        SECRET_KEYWORDS.any { text.contains(it, ignoreCase = true) }

    /**
     * 将具体网址、邮箱、金额、长数字串及引号内字面量脱敏为参数占位符，保留显式声明的应用包名。
     */
    fun sanitize(text: String, allowedPackages: Set<String> = emptySet(), placeholder: String = "<参数>"): String {
        val placeholders = HashMap<String, String>()
        var working = text
        allowedPackages.forEachIndexed { idx, pkg ->
            if (pkg.isNotBlank() && working.contains(pkg)) {
                val token = "__PKG_TOKEN_${idx}__"
                placeholders[token] = pkg
                working = working.replace(pkg, token)
            }
        }
        working = URL_REGEX.replace(working, placeholder)
        working = EMAIL_REGEX.replace(working, placeholder)
        working = AMOUNT_REGEX.replace(working, placeholder)
        working = QUOTED_REGEX.replace(working) { match ->
            val inner = match.groupValues[2]
            if (inner.startsWith("<") && inner.endsWith(">")) match.value else "${match.groupValues[1]}$placeholder${match.groupValues[3]}"
        }
        working = DIGIT_GROUP_REGEX.replace(working, placeholder)
        placeholders.forEach { (token, pkg) -> working = working.replace(token, pkg) }
        return working
    }
}

object PhoneSkillValidator {
    const val MAX_BODY_CHARS = 4000
    val NAME_REGEX = Regex("^phone-[a-z0-9][a-z0-9-]{1,57}$")

    private val ZH_SECTIONS = listOf("## 入口", "## 步骤", "## 容易出错的地方", "## 怎样算办成", "## 什么时候停下交给你")
    private val EN_SECTIONS = listOf("## Entry", "## Steps", "## Pitfalls", "## Success criteria", "## When to hand off")

    data class ValidationResult(
        val valid: Boolean,
        val error: String? = null,
    )

    fun validate(name: String, body: String): ValidationResult {
        if (!NAME_REGEX.matches(name)) {
            return ValidationResult(false, "技能标识必须匹配 phone-<小写字母数字连字符>")
        }
        if (body.length > MAX_BODY_CHARS) {
            return ValidationResult(false, "技能正文超过 $MAX_BODY_CHARS 字符上限")
        }
        if (PhoneSkillSanitizer.containsSecretFieldReference(body)) {
            return ValidationResult(false, "技能正文包含敏感秘密字段词，已拒绝落盘")
        }
        val sections = when {
            ZH_SECTIONS.all { body.contains(it) } -> ZH_SECTIONS
            EN_SECTIONS.all { body.contains(it) } -> EN_SECTIONS
            else -> return ValidationResult(false, "缺少固定五节结构（入口/步骤/容易出错的地方/怎样算办成/什么时候停下交给你）")
        }
        val positions = sections.map { body.indexOf(it) }
        if (positions.zipWithNext().any { (a, b) -> a >= b }) {
            return ValidationResult(false, "五节顺序不正确")
        }
        for (i in sections.indices) {
            val start = positions[i] + sections[i].length
            val end = if (i + 1 < sections.size) positions[i + 1] else body.length
            if (body.substring(start, end).trim().isEmpty()) {
                return ValidationResult(false, "节「${sections[i]}」不能为空")
            }
        }
        return ValidationResult(true)
    }
}

object PhoneSkillStateMachine {
    private const val WINDOW_SIZE = 3
    private const val DISABLE_THRESHOLD_MISSES = 2
    private const val HISTORY_LIMIT = 5

    fun acceptDraft(record: PhoneSkillRecord, nowMs: Long): PhoneSkillRecord {
        val initialState = if (record.successCount > 0) PhoneSkillState.TRUSTED else PhoneSkillState.TRIAL
        return record.copy(
            state = initialState,
            disableReason = null,
            updatedAtMs = nowMs,
        )
    }

    fun recordOutcome(
        record: PhoneSkillRecord,
        outcome: PhoneSkillOutcome,
        nowMs: Long,
    ): PhoneSkillRecord {
        if (record.state == PhoneSkillState.DRAFT || record.state == PhoneSkillState.DISABLED) {
            return record
        }
        val nextHistory = (record.recentOutcomes + outcome).takeLast(HISTORY_LIMIT)
        return when (outcome) {
            PhoneSkillOutcome.VOID -> record.copy(
                voidCount = record.voidCount + 1,
                recentOutcomes = nextHistory,
                updatedAtMs = nowMs,
            )
            PhoneSkillOutcome.OK -> record.copy(
                state = PhoneSkillState.TRUSTED,
                disableReason = null,
                successCount = record.successCount + 1,
                recentOutcomes = nextHistory,
                updatedAtMs = nowMs,
            )
            PhoneSkillOutcome.MISS -> {
                val evaluable = nextHistory.filter { it == PhoneSkillOutcome.OK || it == PhoneSkillOutcome.MISS }
                val window = evaluable.takeLast(WINDOW_SIZE)
                val shouldDisable = window.count { it == PhoneSkillOutcome.MISS } >= DISABLE_THRESHOLD_MISSES
                record.copy(
                    state = if (shouldDisable) PhoneSkillState.DISABLED else record.state,
                    disableReason = if (shouldDisable) PhoneSkillDisableReason.MISSES else record.disableReason,
                    missCount = record.missCount + 1,
                    recentOutcomes = nextHistory,
                    updatedAtMs = nowMs,
                )
            }
        }
    }

    fun manualDisable(record: PhoneSkillRecord, nowMs: Long): PhoneSkillRecord =
        record.copy(
            state = PhoneSkillState.DISABLED,
            disableReason = PhoneSkillDisableReason.MANUAL,
            updatedAtMs = nowMs,
        )

    fun restore(record: PhoneSkillRecord, nowMs: Long): PhoneSkillRecord =
        record.copy(
            state = if (record.successCount > 0) PhoneSkillState.TRUSTED else PhoneSkillState.TRIAL,
            disableReason = null,
            recentOutcomes = emptyList(),
            updatedAtMs = nowMs,
        )
}
