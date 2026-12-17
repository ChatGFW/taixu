package top.wkbin.taixu.runtime.bridge

import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

const val ERROR_STATE_CHANGE_UNCONFIRMED = "STATE_CHANGE_UNCONFIRMED"

/**
 * 宿主写操作「写前读 + 写后回读」核验报告：
 * - `before` / `after` / `expected` 明确区分“写入前状态、预期状态与实际回读状态”；
 * - `changed` 表示写入前后是否发生真实变化；
 * - `verified` 表示 `after` 是否确实达到 `expected`；若未达到则返回 `STATE_CHANGE_UNCONFIRMED`。
 */
@Serializable
data class StateVerificationReport(
    val target: String,
    val before: String?,
    val expected: String,
    val after: String?,
    val changed: Boolean,
    val verified: Boolean,
    val errorCode: String? = null,
) {
    fun formatForAgent(): String = buildString {
        if (!verified) {
            append('[').append(errorCode ?: ERROR_STATE_CHANGE_UNCONFIRMED).append("] ")
            append("写入已提交，但回读未能确认目标状态：")
        } else {
            append("状态变更已回读确认：")
        }
        append(target)
        append(" | before=").append(before ?: "<null>")
        append(" | expected=").append(expected)
        append(" | after=").append(after ?: "<null>")
        append(" | changed=").append(changed)
        append(" | verified=").append(verified)
    }
}

object StateVerification {
    fun verify(
        target: String,
        before: String?,
        expected: String,
        after: String?,
        matcher: (actual: String?, expected: String) -> Boolean = { actual, exp -> actual?.trim() == exp.trim() },
    ): StateVerificationReport {
        val normBefore = normalizeSettingValue(before)
        val normAfter = normalizeSettingValue(after)
        val verified = matcher(normAfter, expected)
        val changed = normBefore != normAfter
        return StateVerificationReport(
            target = target,
            before = normBefore,
            expected = expected,
            after = normAfter,
            changed = changed,
            verified = verified,
            errorCode = if (verified) null else ERROR_STATE_CHANGE_UNCONFIRMED,
        )
    }

    suspend fun pollReadback(
        target: String,
        before: String?,
        expected: String,
        attempts: Int = DEFAULT_READBACK_ATTEMPTS,
        delayMs: Long = DEFAULT_READBACK_DELAY_MS,
        matcher: (actual: String?, expected: String) -> Boolean = { actual, exp -> actual?.trim() == exp.trim() },
        read: suspend () -> String?,
    ): StateVerificationReport {
        val count = attempts.coerceAtLeast(1)
        var latest = read()
        var report = verify(target, before, expected, latest, matcher)
        var attempt = 1
        while (!report.verified && attempt < count) {
            if (delayMs > 0) delay(delayMs)
            latest = read()
            report = verify(target, before, expected, latest, matcher)
            attempt++
        }
        return report
    }

    internal fun normalizeSettingValue(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        return if (trimmed == "null") null else trimmed
    }

    private const val DEFAULT_READBACK_ATTEMPTS = 3
    private const val DEFAULT_READBACK_DELAY_MS = 120L
}
