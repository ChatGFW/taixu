package top.wkbin.taixu.runtime.gui

/**
 * 无障碍服务自愈重绑状态机（净室移植自 dsh-Go A11yKeeper KeeperPlan）：
 * - 服务未列在 `enabled_accessibility_services` 时执行 [Step.ADD]；
 * - 已列在设置中但持续超过 [unboundTimeoutMs] 仍未绑定（系统「无法运行」僵尸态）时执行 [Step.REBIND]
 *   （先摘除再重新写入以触发 AccessibilityManagerService 重建 Binder 连接）；
 * - 连续写入采用指数退避（5s -> 10s -> 20s ... 最高 10 分钟），稳定运行超过 [stableResetMs] 后重置退避。
 */
internal class AccessibilityKeeperPlan(
    private val componentPackage: String,
    private val componentClass: String,
    private val unboundTimeoutMs: Long = UNBOUND_TIMEOUT_MS,
    private val stableResetMs: Long = STABLE_RESET_MS,
) {
    enum class Step { NONE, ADD, REBIND }

    private val componentName = "$componentPackage/$componentClass"
    private var unboundSinceMs: Long = NEVER
    private var stableSinceMs: Long = NEVER
    private var attempts: Int = 0
    private var nextAllowedAtMs: Long = 0L

    @Synchronized
    fun reset() {
        unboundSinceMs = NEVER
        stableSinceMs = NEVER
        attempts = 0
        nextAllowedAtMs = 0L
    }

    @Synchronized
    fun next(listedServices: String?, connected: Boolean, nowElapsedMs: Long): Step {
        if (connected) {
            unboundSinceMs = NEVER
            if (stableSinceMs == NEVER) stableSinceMs = nowElapsedMs
            if (nowElapsedMs - stableSinceMs >= stableResetMs) {
                attempts = 0
                nextAllowedAtMs = 0L
            }
            return Step.NONE
        }
        stableSinceMs = NEVER

        val step = if (!isListed(listedServices)) {
            unboundSinceMs = NEVER
            Step.ADD
        } else {
            if (unboundSinceMs == NEVER) unboundSinceMs = nowElapsedMs
            if (nowElapsedMs - unboundSinceMs < unboundTimeoutMs) {
                return Step.NONE
            }
            Step.REBIND
        }
        if (nowElapsedMs < nextAllowedAtMs) return Step.NONE
        attempts = (attempts + 1).coerceAtMost(8)
        nextAllowedAtMs = nowElapsedMs + backoffMs(attempts)
        unboundSinceMs = NEVER
        return step
    }

    fun isListed(rawServices: String?): Boolean =
        rawServices.orEmpty().split(':').any(::matchesSelf)

    /** 保留已有第三方无障碍服务，仅在缺失时追加本服务。 */
    fun withService(rawServices: String?): String {
        val entries = rawServices.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
        if (entries.any(::matchesSelf)) return entries.joinToString(":")
        return (entries + componentName).joinToString(":")
    }

    /** 保留其余无障碍服务，仅摘除本服务（完整名或短类名形式）。 */
    fun withoutService(rawServices: String?): String =
        rawServices.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "null" && !matchesSelf(it) }
            .joinToString(":")

    private fun matchesSelf(entry: String): Boolean {
        val trimmed = entry.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || trimmed.substring(0, slash) != componentPackage) return false
        val cls = trimmed.substring(slash + 1)
        return cls == componentClass || (cls.startsWith('.') && "$componentPackage$cls" == componentClass)
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE
        const val UNBOUND_TIMEOUT_MS = 3_000L
        const val STABLE_RESET_MS = 60_000L
        private const val FIRST_WAIT_MS = 5_000L
        private const val MAX_WAIT_MS = 10L * 60_000L

        fun backoffMs(attempt: Int): Long = minOf(FIRST_WAIT_MS shl (attempt - 1).coerceIn(0, 7), MAX_WAIT_MS)
    }
}
