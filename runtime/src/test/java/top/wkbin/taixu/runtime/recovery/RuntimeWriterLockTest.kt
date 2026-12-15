package top.wkbin.taixu.runtime.recovery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.wkbin.taixu.runtime.proot.ProotProcessReader

class RuntimeWriterLockTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fakeStat(pid: Int, ppid: Int, startTicks: String, state: Char = 'S'): String =
        "$pid (taixu-node) $state $ppid 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 $startTicks 0 0"

    @Test
    fun `detects busy live lock takes over dead or pid-reused or legacy locks and releases safely`() {
        val lockFile = File(tempFolder.newFolder("locks"), "runtime-writer.lock")
        val stats = mutableMapOf(
            1001 to fakeStat(1001, 1, "5555"),
            2002 to fakeStat(2002, 1, "9999"),
        )
        val fakeReader = object : ProotProcessReader {
            override fun pids(): List<Int> = stats.keys.toList()
            override fun uid(pid: Int): Int? = if (pid in stats) 1000 else null
            override fun stat(pid: Int): String = stats[pid] ?: error("No such pid")
            override fun cmdline(pid: Int): String = ""
            override fun environ(pid: Int): String = ""
            override fun cwd(pid: Int): String = "/"
        }
        var nowMs = 100_000L
        val locker = RuntimeWriterLock(reader = fakeReader, clock = { nowMs })

        // 1. 首次加锁成功
        val first = locker.tryAcquire(lockFile, currentPid = 1001, currentStartTicks = "5555")
        assertTrue(first is RuntimeWriterLock.AcquireResult.Acquired)
        assertNull((first as RuntimeWriterLock.AcquireResult.Acquired).tookOver)

        // 2. 持锁进程仍在运行且 startTimeTicks 一致 -> Busy
        val busy = locker.tryAcquire(lockFile, currentPid = 2002, currentStartTicks = "9999")
        assertEquals(RuntimeWriterLock.AcquireResult.Busy(1001), busy)

        // 3. 模拟重启后 PID=1001 被无关进程复用（startTimeTicks 变化）-> PID_REUSED 接管
        stats[1001] = fakeStat(1001, 1, "88888")
        val reused = locker.tryAcquire(lockFile, currentPid = 2002, currentStartTicks = "9999")
        assertTrue(reused is RuntimeWriterLock.AcquireResult.Acquired)
        assertEquals(RuntimeWriterLock.TakeoverReason.PID_REUSED, (reused as RuntimeWriterLock.AcquireResult.Acquired).tookOver)
        // 旧租约不得误删新持有者的锁
        assertFalse(first.lease.release())
        assertTrue(lockFile.isFile)
        assertTrue(reused.lease.release())
        assertFalse(lockFile.isFile)

        // 4. 旧式纯 PID 锁超时 -> LEGACY_EXPIRED 接管
        lockFile.writeText("1001")
        lockFile.setLastModified(nowMs - 20_000L)
        val legacy = locker.tryAcquire(lockFile, currentPid = 2002, currentStartTicks = "9999")
        assertEquals(RuntimeWriterLock.TakeoverReason.LEGACY_EXPIRED, (legacy as RuntimeWriterLock.AcquireResult.Acquired).tookOver)

        // 5. 损坏锁文件 -> CORRUPT 接管
        lockFile.writeText("{corrupt")
        val corrupt = locker.tryAcquire(lockFile, currentPid = 2002, currentStartTicks = "9999")
        assertEquals(RuntimeWriterLock.TakeoverReason.CORRUPT, (corrupt as RuntimeWriterLock.AcquireResult.Acquired).tookOver)
    }
}
