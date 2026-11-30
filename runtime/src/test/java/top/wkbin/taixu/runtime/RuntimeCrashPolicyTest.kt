package top.wkbin.taixu.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeCrashPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun classifiesDiskFullSigsysProotAndExternalKills() {
        val noSpace = RuntimeCrashClassifier.classify(1, "write error: No space left on device")
        assertEquals(SandboxFailureKind.NO_SPACE, noSpace.kind)

        val sigsys = RuntimeCrashClassifier.classify(RuntimeCrashClassifier.SIGSYS_EXIT_CODE, "")
        assertEquals(SandboxFailureKind.SECCOMP_SIGSYS, sigsys.kind)

        val proot = RuntimeCrashClassifier.classify(
            1,
            "proot error: execve(\"/usr/bin/env\"): Permission denied",
            ready = false,
        )
        assertEquals(SandboxFailureKind.LAUNCH_FAILED, proot.kind)

        val killed = RuntimeCrashClassifier.classify(137, "", upMs = 90_000L, ready = true)
        assertEquals(SandboxFailureKind.KILLED, killed.kind)
    }

    @Test
    fun safeModeIgnoresExternalKillsAndPromotesAfterProbation() {
        val killedReport = SandboxCrashReport(
            kind = SandboxFailureKind.KILLED,
            exitCode = 137,
            summary = null,
            upMs = 90_000L,
            safeMode = false,
        )
        val afterKill = RuntimeSafeModePolicy.onFailure(SafeModeState.OFF, 0, killedReport)
        assertEquals(SafeModeState.OFF, afterKill.nextState)
        assertEquals(0, afterKill.nextStrikes)

        assertEquals(5_000L, RuntimeSafeModePolicy.autoRestartDelayMs(SandboxFailureKind.KILLED, 137, 90_000L, emptyList(), 1_000_000L))
        assertEquals(15_000L, RuntimeSafeModePolicy.autoRestartDelayMs(SandboxFailureKind.KILLED, 137, 90_000L, listOf(990_000L), 1_000_000L))
        assertNull(RuntimeSafeModePolicy.autoRestartDelayMs(SandboxFailureKind.KILLED, 137, 10_000L, emptyList(), 1_000_000L))

        val startupFail = SandboxCrashReport(SandboxFailureKind.STARTUP_FAILED, 1, "boom", null, safeMode = false)
        val strike1 = RuntimeSafeModePolicy.onFailure(SafeModeState.OFF, 0, startupFail)
        assertEquals(SafeModeState.OFF, strike1.nextState)
        val strike2 = RuntimeSafeModePolicy.onFailure(strike1.nextState, strike1.nextStrikes, startupFail)
        assertEquals(SafeModeState.ON, strike2.nextState)

        val probation = RuntimeSafeModePolicy.onStartRequest(SafeModeState.ON, requestSafeMode = false)
        assertEquals(SafeModeState.PROBATION, probation)
        assertEquals(SafeModeState.OFF, RuntimeSafeModePolicy.onHealthyElapsed(probation, 120_000L))
    }

    @Test
    fun trackerPersistsSafeModeAndTransitionsThroughProbation() {
        val stateFile = File(tempFolder.root, "safe-mode.json")
        val tracker = RuntimeSafeModeTracker(stateFile)

        // KILLED不增加strikes
        tracker.onProcessExited(exitCode = 137, outputTail = "", upMs = 90_000L, ready = true)
        assertEquals(SafeModeState.OFF, tracker.snapshot.value.state)
        assertEquals(0, tracker.snapshot.value.strikes)

        // 连续两次启动失败转入救援模式并持久化
        tracker.onProcessExited(exitCode = 1, outputTail = "taixu: fatal: boot fail", upMs = null, ready = false)
        assertEquals(1, tracker.snapshot.value.strikes)
        tracker.onProcessExited(exitCode = 1, outputTail = "taixu: fatal: boot fail", upMs = null, ready = false)
        assertEquals(SafeModeState.ON, tracker.snapshot.value.state)

        val reloaded = RuntimeSafeModeTracker(stateFile)
        assertEquals(SafeModeState.ON, reloaded.snapshot.value.state)
        assertEquals(2, reloaded.snapshot.value.strikes)

        reloaded.tryExitSafeMode()
        assertEquals(SafeModeState.PROBATION, reloaded.snapshot.value.state)
        reloaded.onHealthyElapsed(120_000L)
        assertEquals(SafeModeState.OFF, reloaded.snapshot.value.state)
        assertEquals(0, reloaded.snapshot.value.strikes)
    }
}
