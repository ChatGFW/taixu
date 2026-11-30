package top.wkbin.taixu.runtime

/**
 * 沙箱运行失败归因与 SafeMode / 自动恢复策略（纯 Kotlin，可直接在 JVM 单测）。
 *
 * 将「系统外部强杀（KILLED）」与「启动期/早期内部崩溃（STARTUP_FAILED / CRASHED_EARLY）」
 * 严格区分：外部强杀不扣减插件/环境信誉分，而走限次指数退避恢复；连续内部崩溃才进入 SafeMode。
 */
enum class SandboxFailureKind(val wire: String) {
    LAUNCH_FAILED("launchFailed"),
    STARTUP_FAILED("startupFailed"),
    CRASHED_EARLY("crashedEarly"),
    CRASHED_LATE("crashedLate"),
    KILLED("killed"),
    NO_SPACE("noSpace"),
    SECCOMP_SIGSYS("seccompSigsys");

    /** 是否计入触发 SafeMode 的连续失败次数。 */
    val countsTowardSafeMode: Boolean
        get() = this == LAUNCH_FAILED || this == STARTUP_FAILED || this == CRASHED_EARLY
}

enum class SafeModeState(val wire: String) {
    OFF("off"),
    ON("on"),
    PROBATION("probation"),
}

data class SandboxCrashReport(
    val kind: SandboxFailureKind,
    val exitCode: Int,
    val summary: String?,
    val upMs: Long?,
    val safeMode: Boolean,
    val prootCompatibilityFailure: Boolean = false,
)

object RuntimeCrashClassifier {
    const val EARLY_WINDOW_MS = 120_000L
    const val SIGSYS_EXIT_CODE = 128 + 31

    private val NO_SPACE_PATTERN = Regex("ENOSPC|No space left on device", RegexOption.IGNORE_CASE)
    private val PROOT_ASSERT_PATTERN = Regex("tracee/event\\.c.*assertion .* failed")
    private val PROOT_EXEC_PATTERN = Regex(
        "proot error: execve\\(.*\\): (Permission denied|Too many symbolic links|No such file or directory)",
    )
    private val FATAL_MARKERS = listOf(
        Regex("^taixu: fatal:", RegexOption.IGNORE_CASE),
        Regex("^dsh: (startup failed|fatal )", RegexOption.IGNORE_CASE),
        Regex("FATAL ERROR: .*Allocation failed", RegexOption.IGNORE_CASE),
    )

    fun classify(
        exitCode: Int,
        outputTail: String,
        upMs: Long? = null,
        ready: Boolean = upMs != null,
        safeMode: Boolean = false,
    ): SandboxCrashReport {
        val lines = outputTail.lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .toList()
        val firstFatal = lines.firstOrNull { line -> FATAL_MARKERS.any { it.containsMatchIn(line) } }
        val prootError = lines.firstOrNull { line ->
            PROOT_ASSERT_PATTERN.containsMatchIn(line) || PROOT_EXEC_PATTERN.containsMatchIn(line)
        }
        val noSpaceLine = lines.firstOrNull { NO_SPACE_PATTERN.containsMatchIn(it) }

        val kind = when {
            noSpaceLine != null -> SandboxFailureKind.NO_SPACE
            exitCode == SIGSYS_EXIT_CODE -> SandboxFailureKind.SECCOMP_SIGSYS
            prootError != null && !ready -> SandboxFailureKind.LAUNCH_FAILED
            firstFatal != null && !ready -> SandboxFailureKind.STARTUP_FAILED
            firstFatal != null && (upMs == null || upMs < EARLY_WINDOW_MS) -> SandboxFailureKind.CRASHED_EARLY
            firstFatal != null -> SandboxFailureKind.CRASHED_LATE
            else -> SandboxFailureKind.KILLED
        }
        val summary = (noSpaceLine ?: prootError ?: firstFatal ?: lines.lastOrNull())
            ?.replace(Regex("\\s+"), " ")
            ?.take(240)
        return SandboxCrashReport(
            kind = kind,
            exitCode = exitCode,
            summary = summary,
            upMs = upMs,
            safeMode = safeMode,
            prootCompatibilityFailure = prootError != null,
        )
    }
}

object RuntimeSafeModePolicy {
    const val STRIKE_LIMIT = 2
    const val HEALTHY_WINDOW_MS = 120_000L
    const val MIN_RESTART_UPTIME_MS = 60_000L
    const val RESTART_WINDOW_MS = 600_000L

    private val BACKOFF_DELAYS_MS = listOf(5_000L, 15_000L, 45_000L)

    data class TransitionOutcome(
        val nextState: SafeModeState,
        val nextStrikes: Int,
        val restartInSafeMode: Boolean,
        val notice: String? = null,
    )

    /**
     * 仅对稳定运行超过 60 秒后遭遇外部强杀（KILLED）的进程提供 10 分钟内最多 3 次指数退避重启。
     */
    fun autoRestartDelayMs(
        kind: SandboxFailureKind,
        exitCode: Int,
        upMs: Long?,
        recentRestartTimestamps: List<Long>,
        nowMs: Long,
    ): Long? {
        if (kind != SandboxFailureKind.KILLED || exitCode == 0) return null
        if (upMs == null || upMs <= MIN_RESTART_UPTIME_MS) return null
        val recentCount = recentRestartTimestamps.count { nowMs - it < RESTART_WINDOW_MS }
        return BACKOFF_DELAYS_MS.getOrNull(recentCount)
    }

    fun onStartRequest(current: SafeModeState, requestSafeMode: Boolean?): SafeModeState = when (requestSafeMode) {
        true -> SafeModeState.ON
        false -> if (current == SafeModeState.ON) SafeModeState.PROBATION else current
        null -> current
    }

    fun onFailure(
        currentState: SafeModeState,
        currentStrikes: Int,
        report: SandboxCrashReport,
        autoSafeModeEnabled: Boolean = true,
    ): TransitionOutcome {
        if (report.safeMode || !report.kind.countsTowardSafeMode) {
            return TransitionOutcome(currentState, currentStrikes, restartInSafeMode = false)
        }
        val nextStrikes = currentStrikes + 1
        return when {
            currentState == SafeModeState.PROBATION -> TransitionOutcome(
                nextState = SafeModeState.ON,
                nextStrikes = nextStrikes,
                restartInSafeMode = true,
                notice = "正常模式观察期再次失败，已退回救援模式。",
            )
            nextStrikes >= STRIKE_LIMIT && autoSafeModeEnabled -> TransitionOutcome(
                nextState = SafeModeState.ON,
                nextStrikes = nextStrikes,
                restartInSafeMode = true,
                notice = "沙箱连续两次启动异常，已自动切换到救援模式。",
            )
            else -> TransitionOutcome(
                nextState = currentState,
                nextStrikes = nextStrikes,
                restartInSafeMode = false,
            )
        }
    }

    fun onHealthyElapsed(currentState: SafeModeState, upMs: Long): SafeModeState =
        if (currentState == SafeModeState.PROBATION && upMs >= HEALTHY_WINDOW_MS) {
            SafeModeState.OFF
        } else {
            currentState
        }
}
