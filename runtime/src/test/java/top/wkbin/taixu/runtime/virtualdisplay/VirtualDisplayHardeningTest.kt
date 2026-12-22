package top.wkbin.taixu.runtime.virtualdisplay

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VirtualDisplayHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `audio muter handles ref counting, exemptions, dumpsys audit, and crash recovery ledger`() = runBlocking {
        val ledger = File(tempFolder.root, "vd-mute-ledger.json")
        val commands = mutableListOf<String>()
        val visibleOnMain = mutableSetOf("com.visible.app")
        val muter = VirtualDisplayAudioMuter(
            ownPackageName = "top.wkbin.taixu",
            ledgerFile = ledger,
            runShell = { cmd ->
                commands += cmd
                if (cmd.startsWith("cmd appops get")) "PLAY_AUDIO: allow" else ""
            },
            isVisibleOnMainScreen = { it in visibleOnMain },
        )

        assertFalse(muter.muteForSession("s1", "top.wkbin.taixu"))
        assertFalse(muter.muteForSession("s1", "com.android.systemui"))
        assertFalse(muter.muteForSession("s1", "com.visible.app"))

        assertTrue(muter.muteForSession("s1", "com.video.app"))
        assertTrue(muter.muteForSession("s2", "com.video.app"))
        assertTrue(ledger.exists())
        assertEquals(1, commands.count { it == "cmd appops set com.video.app PLAY_AUDIO ignore" })

        val leaking = muter.auditAudiblePackages(
            """
            AudioPlaybackConfiguration piid:1 state:started package:com.video.app mutedState=none
            AudioPlaybackConfiguration piid:2 state:started package:com.video.app mutedState=0x01
            """.trimIndent(),
        )
        assertEquals(setOf("com.video.app"), leaking)
        assertTrue(muter.needsFallbackMute("com.video.app"))

        // Releasing first session keeps mute because s2 still holds it.
        muter.releasePackage("s1", "com.video.app")
        assertEquals(0, commands.count { it == "cmd appops set com.video.app PLAY_AUDIO allow" })

        // Simulating fresh process reading orphaned ledger.
        val recoveredCommands = mutableListOf<String>()
        val restartedMuter = VirtualDisplayAudioMuter(
            ownPackageName = "top.wkbin.taixu",
            ledgerFile = ledger,
            runShell = { cmd -> recoveredCommands += cmd; "" },
        )
        assertEquals(1, restartedMuter.restoreOrphanedMutes())
        assertEquals(listOf("cmd appops set com.video.app PLAY_AUDIO allow"), recoveredCommands)
        assertFalse(ledger.exists())
    }

    @Test
    fun `orientation sync never touches main display and detects letterbox rotation`() {
        assertNull(VirtualDisplayOrientationSync.fullscreenModeCommand(0))
        assertNull(VirtualDisplayOrientationSync.fullscreenModeCommand(-1))
        assertNull(VirtualDisplayOrientationSync.lockRotationCommand(0, 1))
        assertNull(VirtualDisplayOrientationSync.unlockRotationCommand(0))
        assertEquals("wm set-display-windowing-mode -d 2 1", VirtualDisplayOrientationSync.fullscreenModeCommand(2))
        // 回归保护：displayId=5 时必须通过 -d 绑定目标虚拟屏并传 mode_id=1，禁止把 5 当作主屏 freeform 模式。
        assertEquals("wm set-display-windowing-mode -d 5 1", VirtualDisplayOrientationSync.fullscreenModeCommand(5))
        assertEquals("wm user-rotation -d 2 lock 1", VirtualDisplayOrientationSync.lockRotationCommand(2, 1))
        assertEquals("wm user-rotation -d 2 free", VirtualDisplayOrientationSync.unlockRotationCommand(2))

        assertEquals(
            VirtualDisplayOrientationSync.ROTATION_90,
            VirtualDisplayOrientationSync.computeTargetRotation(1920, 1080, 1080, 2400),
        )
        assertEquals(
            VirtualDisplayOrientationSync.ROTATION_0,
            VirtualDisplayOrientationSync.computeTargetRotation(1080, 1920, 2400, 1080),
        )
        assertNull(VirtualDisplayOrientationSync.computeTargetRotation(1080, 1920, 1080, 2400))

        assertTrue(VirtualDisplayOrientationSync.needsScreenOffFocusWorkaround(36, isMainScreenInteractive = false))
        assertFalse(VirtualDisplayOrientationSync.needsScreenOffFocusWorkaround(36, isMainScreenInteractive = true))
        assertFalse(VirtualDisplayOrientationSync.needsScreenOffFocusWorkaround(35, isMainScreenInteractive = false))
    }

    @Test
    fun `app exclusive scheduler wakes waiters on release and detects 2-task and 3-task deadlocks`() = runBlocking {
        val scheduler = AppExclusiveScheduler()
        assertEquals(AppExclusiveScheduler.AcquireResult.Acquired, scheduler.tryAcquire("s1", "app.a"))
        assertEquals(AppExclusiveScheduler.AcquireResult.Acquired, scheduler.tryAcquire("s2", "app.b"))
        assertEquals(AppExclusiveScheduler.AcquireResult.InUseBy("s1"), scheduler.tryAcquire("s2", "app.a"))

        // 2-task deadlock: s1 waits app.b (owned by s2), s2 requests app.a (owned by s1).
        val waiter = async { scheduler.awaitAndAcquire("s1", "app.b", timeoutMs = 5_000L) }
        delay(40L)
        val deadlock2 = scheduler.awaitAndAcquire("s2", "app.a", timeoutMs = 5_000L)
        assertTrue(deadlock2 is AppExclusiveScheduler.AcquireResult.DeadlockDetected)
        scheduler.releaseSession("s2")
        assertEquals(AppExclusiveScheduler.AcquireResult.Acquired, waiter.await())

        // 3-task deadlock: sA owns a, sB owns b, sC owns c.
        val s3 = AppExclusiveScheduler()
        s3.tryAcquire("sA", "a"); s3.tryAcquire("sB", "b"); s3.tryAcquire("sC", "c")
        val w1 = async { s3.awaitAndAcquire("sA", "b", 5_000L) }
        val w2 = async { s3.awaitAndAcquire("sB", "c", 5_000L) }
        delay(40L)
        val deadlock3 = s3.awaitAndAcquire("sC", "a", 5_000L)
        assertTrue(deadlock3 is AppExclusiveScheduler.AcquireResult.DeadlockDetected)
        s3.releaseSession("sC"); s3.releaseSession("sB"); s3.releaseSession("sA")
        w1.cancel(); w2.cancel()
    }

    @Test
    fun `audio muter rejects injection names, retains ledger on shell failure, and scheduler handles contention`() = runBlocking {
        var threwPkg = false
        try { VirtualDisplayAudioMuter.setPlayAudioCommand(AppAudioKey("com.a; id"), "ignore") } catch (_: IllegalArgumentException) { threwPkg = true }
        assertTrue(threwPkg)

        var threwMode = false
        try { VirtualDisplayAudioMuter.setPlayAudioCommand(AppAudioKey("com.valid.app"), "ignore; id") } catch (_: IllegalArgumentException) { threwMode = true }
        assertTrue(threwMode)

        val ledger = File(tempFolder.root, "vd-fail-ledger.json")
        var failRestore = true
        val muter = VirtualDisplayAudioMuter(
            ownPackageName = "top.wkbin.taixu",
            ledgerFile = ledger,
            runShell = { cmd ->
                when {
                    cmd.startsWith("cmd appops get") -> "PLAY_AUDIO: allow"
                    cmd.endsWith("allow") && failRestore -> null
                    else -> ""
                }
            },
        )
        assertFalse(muter.muteForSession("s1", "com.bad;reboot"))
        assertTrue(muter.muteForSession("s1", "com.test.app"))
        muter.restoreSession("s1")
        // Restore failed (null) -> ledger must stay intact for later orphan recovery.
        assertTrue(ledger.exists())
        failRestore = false
        assertEquals(1, muter.restoreOrphanedMutes())
        assertFalse(ledger.exists())

        // Multi-waiter contention: loser must keep waiting instead of returning TimedOut early.
        val scheduler = AppExclusiveScheduler()
        assertEquals(AppExclusiveScheduler.AcquireResult.Acquired, scheduler.tryAcquire("owner", "pkg.x"))
        val w1 = async { scheduler.awaitAndAcquire("c1", "pkg.x", 1_500L) }
        val w2 = async { scheduler.awaitAndAcquire("c2", "pkg.x", 1_500L) }
        delay(30L)
        scheduler.releasePackage("owner", "pkg.x")
        delay(30L)
        scheduler.releasePackage("c1", "pkg.x")
        scheduler.releasePackage("c2", "pkg.x")
        assertEquals(AppExclusiveScheduler.AcquireResult.Acquired, w1.await())
        assertEquals(AppExclusiveScheduler.AcquireResult.Acquired, w2.await())

        // Multi-entry orphan ledger: restoring AppA must NOT delete AppB when AppB fails!
        val multiLedger = File(tempFolder.root, "vd-multi-ledger.json")
        var failAppB = true
        val multiMuter = VirtualDisplayAudioMuter(
            ownPackageName = "top.wkbin.taixu",
            ledgerFile = multiLedger,
            runShell = { cmd ->
                when {
                    cmd.startsWith("cmd appops get") -> "PLAY_AUDIO: allow"
                    cmd.contains("com.app.b") && cmd.endsWith("allow") && failAppB -> null
                    else -> ""
                }
            },
        )
        assertTrue(multiMuter.muteForSession("s1", "com.app.a"))
        assertTrue(multiMuter.muteForSession("s1", "com.app.b"))
        multiMuter.restoreSession("s1")
        assertTrue(multiLedger.exists())
        assertTrue(multiMuter.hasPendingLedgerEntries())
        val fresh = VirtualDisplayAudioMuter(
            ownPackageName = "top.wkbin.taixu",
            ledgerFile = multiLedger,
            runShell = { cmd -> if (cmd.contains("com.app.b") && cmd.endsWith("allow") && failAppB) null else "" },
        )
        assertEquals(0, fresh.restoreOrphanedMutes())
        assertTrue(multiLedger.exists())
        failAppB = false
        assertEquals(1, fresh.restoreOrphanedMutes())
        assertFalse(multiLedger.exists())
    }
}
