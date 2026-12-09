package top.wkbin.taixu.runtime.proot

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotProcessReaperTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeProcEnvironment(
        val appPid: Int = 100,
        val appUid: Int = 10123,
    ) : ProotProcessReader, ProotSignalSender {
        var nowNanos: Long = -5_000_000_000L // 验证负起始 nanoTime() 不误判超时
        val processes = linkedMapOf<Int, MutableList<Pair<String, MutableMap<String, Any?>>>>()
        val sentSignals = mutableListOf<Pair<Int, Int>>()
        val unreadablePids = mutableSetOf<Int>()

        fun addProcess(
            pid: Int,
            ppid: Int = 1,
            ticks: String = "100",
            argv: List<String>,
            markerRoot: String? = null,
            cwd: String? = null,
            uid: Int = appUid,
            state: Char = 'S',
            exitAfterSignals: Int = 1,
        ) {
            val map = linkedMapOf<String, Any?>(
                "ppid" to ppid,
                "ticks" to ticks,
                "argv" to argv,
                "marker" to markerRoot,
                "cwd" to cwd,
                "uid" to uid,
                "state" to state,
                "remainingSignals" to exitAfterSignals,
            )
            processes[pid] = mutableListOf(ticks to map)
        }

        override fun pids(): List<Int> = processes.keys.toList()

        override fun uid(pid: Int): Int? {
            if (pid in unreadablePids) error("EACCES")
            return processes[pid]?.lastOrNull()?.second?.get("uid") as? Int
        }

        override fun stat(pid: Int): String {
            val p = processes[pid]!!.last().second
            val ppid = p["ppid"] as Int
            val ticks = p["ticks"] as String
            val st = p["state"] as Char
            // POSIX/Linux /proc/<pid>/stat: starttime sits at 0-based index 19 after ") "
            return "$pid (proc) $st $ppid $pid $pid 0 -1 4194304 10 0 0 0 1 2 0 0 20 0 1 0 $ticks 1024 50"
        }

        override fun cmdline(pid: Int): String {
            val argv = processes[pid]!!.last().second["argv"] as List<*>
            return argv.joinToString("\u0000")
        }

        override fun environ(pid: Int): String {
            val marker = processes[pid]!!.last().second["marker"] as? String ?: return ""
            return "${ProotProcessOwnership.ENV_MARKER}=$marker\u0000"
        }

        override fun cwd(pid: Int): String =
            processes[pid]!!.last().second["cwd"] as? String ?: "/"

        override fun sendSignal(record: ProotProcessRecord, signal: Int, expectedUid: Int): Boolean {
            val entry = processes[record.pid]?.lastOrNull() ?: return false
            val map = entry.second
            if (map["ticks"] != record.startTimeTicks || map["uid"] != expectedUid) return false
            sentSignals += record.pid to signal
            val left = (map["remainingSignals"] as Int) - 1
            if (left <= 0) {
                processes.remove(record.pid)
            } else {
                map["remainingSignals"] = left
            }
            return true
        }
    }

    @Test
    fun `reapDistro isolates target distro and escalates SIGQUIT to SIGKILL on proot`() {
        val ubuntuRoot = tempFolder.newFolder("distros", "ubuntu", "rootfs")
        val alpineRoot = tempFolder.newFolder("distros", "alpine", "rootfs")
        val tmpDir = tempFolder.newFolder("proot-tmp")
        val env = FakeProcEnvironment()

        // 顽固 proot tracer（需第 1 轮 SIGQUIT + 第 2 轮 SIGKILL）及子进程 + 同主机另一发行版进程
        env.addProcess(
            pid = 1001,
            argv = listOf("/data/app/libproot.so", "-r", ubuntuRoot.canonicalPath),
            markerRoot = ubuntuRoot.canonicalPath,
            exitAfterSignals = 2,
        )
        env.addProcess(
            pid = 1002,
            ppid = 1001,
            argv = listOf("/usr/bin/node", "server.js"),
            cwd = "/data/user/0/app/workspace",
            exitAfterSignals = 1,
        )
        env.addProcess(
            pid = 2001,
            argv = listOf("/data/app/libproot.so", "-r", alpineRoot.canonicalPath),
            markerRoot = alpineRoot.canonicalPath,
            cwd = alpineRoot.canonicalPath,
        )

        val reaper = ProotProcessReaper.forTesting(
            reader = env,
            signalSender = env,
            uidProvider = { env.appUid },
            pidProvider = { env.appPid },
            nanoTime = { env.nowNanos },
            sleepMs = { env.nowNanos += it * 1_000_000L },
        )

        val result = reaper.reapDistro(ubuntuRoot, tmpDir = tmpDir, allowObservationGap = false)
        assertTrue("Expected complete reap but got $result", result.complete)
        assertFalse(result.ownedRemaining)
        assertEquals(setOf(1001, 1002), result.signaledPids)
        assertFalse(2001 in result.signaledPids)
        // alpine proot 仍存活 => 不应清理共享 proot-tmp
        assertFalse(result.canPruneTemp)
        assertTrue(env.processes.containsKey(2001))

        // 验证首轮给 proot 发 SIGQUIT(3)、子进程直接 SIGKILL(9)，次轮 proot 升级 SIGKILL(9)
        assertEquals(
            listOf(
                1001 to ProotProcessReaper.SIGNAL_SIGQUIT,
                1002 to ProotProcessReaper.SIGNAL_SIGKILL,
                1001 to ProotProcessReaper.SIGNAL_SIGKILL,
            ),
            env.sentSignals,
        )
    }

    @Test
    fun `canPruneTemp becomes true once no proot or tmp holder remains`() {
        val ubuntuRoot = tempFolder.newFolder("distros", "u", "rootfs")
        val tmpDir = tempFolder.newFolder("proot-tmp")
        val env = FakeProcEnvironment()
        env.addProcess(
            pid = 501,
            argv = listOf("/app/libproot.so", "-r", ubuntuRoot.canonicalPath),
            markerRoot = ubuntuRoot.canonicalPath,
            exitAfterSignals = 1,
        )

        val reaper = ProotProcessReaper.forTesting(
            reader = env,
            signalSender = env,
            uidProvider = { env.appUid },
            pidProvider = { env.appPid },
            nanoTime = { env.nowNanos },
            sleepMs = { env.nowNanos += it * 1_000_000L },
        )

        val result = reaper.reapDistro(ubuntuRoot, tmpDir = tmpDir)
        assertTrue("Expected complete reap but got $result", result.complete)
        assertTrue(result.canPruneTemp)
        assertEquals(setOf(501), result.signaledPids)
    }

    @Test
    fun `pid reuse with changed startTimeTicks is not signaled twice`() {
        val rootfs = tempFolder.newFolder("rootfs_reuse")
        val env = FakeProcEnvironment()
        env.addProcess(
            pid = 707,
            ticks = "1000",
            argv = listOf("/app/libproot.so", "-r", rootfs.canonicalPath),
            markerRoot = rootfs.canonicalPath,
            exitAfterSignals = 1,
        )
        // 用自定义 signalSender：第 1 次发完信号后，内核立即复用 pid=707 给一个无关进程(ticks="9999")
        val signals = mutableListOf<Int>()
        val customSender = ProotSignalSender { record, signal, _ ->
            signals += record.pid
            if (record.startTimeTicks == "1000") {
                env.processes.remove(707)
                env.addProcess(
                    pid = 707,
                    ticks = "9999",
                    argv = listOf("/system/bin/app_process"),
                    cwd = "/",
                )
                true
            } else {
                false
            }
        }
        val reaper = ProotProcessReaper.forTesting(
            reader = env,
            signalSender = customSender,
            uidProvider = { env.appUid },
            pidProvider = { env.appPid },
            nanoTime = { env.nowNanos },
            sleepMs = { env.nowNanos += it * 1_000_000L },
        )
        val res = reaper.reapDistro(rootfs)
        assertTrue(res.complete)
        assertEquals(listOf(707), signals)
    }

    @Test
    fun `respects allowObservationGap when unrelated process is unreadable`() {
        val rootfs = tempFolder.newFolder("rootfs")
        val env = FakeProcEnvironment()
        env.addProcess(pid = 888, argv = listOf("/system/bin/sh"), cwd = "/")
        env.unreadablePids += 888

        val strictReaper = ProotProcessReaper.forTesting(
            reader = env,
            signalSender = env,
            uidProvider = { env.appUid },
            pidProvider = { env.appPid },
            nanoTime = { env.nowNanos },
            sleepMs = { env.nowNanos += 50_000_000L },
            deadlineMs = 120L,
            pollIntervalMs = 50L,
        )

        val strict = strictReaper.reapDistro(rootfs, allowObservationGap = false)
        assertFalse(strict.complete)
        assertFalse(strict.ownedRemaining)
        assertEquals(1, strict.uncertainCount)

        val tolerant = strictReaper.reapDistro(rootfs, allowObservationGap = true)
        assertFalse(tolerant.complete)
        assertFalse(tolerant.ownedRemaining)
        assertEquals(1, tolerant.uncertainCount)
        assertEquals(0, env.sentSignals.size)
    }
}
