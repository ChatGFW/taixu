package top.wkbin.taixu.runtime.proot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProotProcessOwnershipTest {

    @Test
    fun `parseStat handles comm with spaces and parentheses`() {
        val sample = "4321 (proot (arm64) helper) S 100 4321 4321 0 -1 4194304 10 0 0 0 1 2 0 0 20 0 1 0 987654 1024 50"
        val parsed = ProotProcessOwnership.parseStat(sample)
        assertNotNull(parsed)
        assertEquals(100, parsed!!.first)
        assertEquals("987654", parsed.second)
    }

    @Test
    fun `scan distinguishes retired missing or zombie from uncertain read failures`() {
        val reader = object : ProotProcessReader {
            override fun pids(): List<Int> = listOf(10, 20, 30, 40, 50)
            override fun uid(pid: Int): Int? = when (pid) {
                20 -> 2000 // different UID -> retired
                30 -> error("EACCES") // read failure -> uncertain
                60 -> null // directory missing -> retired
                else -> 1000
            }

            override fun stat(pid: Int): String = when (pid) {
                40 -> "40 (defunct) Z 10 40 40 0 -1 0 0 0 0 0 0 0 0 0 20 0 1 0 111 0 0"
                else -> "$pid (node) S 10 $pid $pid 0 -1 0 0 0 0 0 0 0 0 20 0 1 0 222 0 0"
            }

            override fun cmdline(pid: Int): String = when (pid) {
                50 -> "/data/app/libproot.so\u0000-r\u0000/data/rootfs/ubuntu"
                else -> error("restricted cmdline")
            }

            override fun environ(pid: Int): String = when (pid) {
                50 -> "PATH=/usr/bin\u0000${ProotProcessOwnership.ENV_MARKER}=/data/rootfs/ubuntu\u0000"
                else -> "PATH=/usr/bin"
            }

            override fun cwd(pid: Int): String = "/data/rootfs/ubuntu/workspace"
        }

        val snapshot = ProotProcessOwnership.scan(reader, uid = 1000, appPid = 10, knownPids = setOf(60))
        // appPid(10) skipped; pid(20) other uid + pid(40) zombie + pid(60) missing dir => retired
        assertTrue(20 in snapshot.retired)
        assertTrue(40 in snapshot.retired)
        assertTrue(60 in snapshot.retired)
        assertTrue(10 !in snapshot.retired)
        // pid(30) uid threw -> uncertain; pid(50) fully clean -> recorded
        assertTrue(30 in snapshot.uncertain)
        assertFalse(snapshot.fullyObserved)

        val record50 = snapshot.records.single { it.pid == 50 }
        assertTrue(record50.isProot)
        assertEquals("/data/rootfs/ubuntu", record50.markerRoot)
        assertEquals("/data/rootfs/ubuntu/workspace", record50.cwd)
    }

    @Test
    fun `owned isolates distro roots and closes over descendants`() {
        val ubuntuRoot = "/data/user/0/top.wkbin.taixu/files/linux-runtime/distros/ubuntu/rootfs"
        val alpineRoot = "/data/user/0/top.wkbin.taixu/files/linux-runtime/distros/alpine/rootfs"

        val ubuntuProot = ProotProcessRecord(
            pid = 101,
            parentPid = 1,
            startTimeTicks = "1000",
            argv = listOf("/app/libproot.so", "-r", ubuntuRoot),
            markerRoot = ubuntuRoot,
            cwd = null,
        )
        val detachedChild = ProotProcessRecord(
            pid = 102,
            parentPid = 101,
            startTimeTicks = "1005",
            argv = listOf("node", "server.js"),
            markerRoot = null,
            cwd = "/data/user/0/top.wkbin.taixu/files/workspace",
        )
        val bindMountedWorker = ProotProcessRecord(
            pid = 103,
            parentPid = 1,
            startTimeTicks = "1010",
            argv = listOf("/app/proot", "--rootfs=$ubuntuRoot", "-b", "$ubuntuRoot/tmp:/tmp"),
            markerRoot = null,
            cwd = null,
        )
        val alpineProcess = ProotProcessRecord(
            pid = 201,
            parentPid = 1,
            startTimeTicks = "2000",
            argv = listOf("/app/libproot.so", "-r", alpineRoot),
            markerRoot = alpineRoot,
            cwd = alpineRoot,
        )
        val knownRetiredStartReuse = ProotProcessRecord(
            pid = 301,
            parentPid = 1,
            startTimeTicks = "9999",
            argv = listOf("sh"),
            markerRoot = null,
            cwd = "/",
        )

        val owned = ProotProcessOwnership.owned(
            records = listOf(ubuntuProot, detachedChild, bindMountedWorker, alpineProcess, knownRetiredStartReuse),
            roots = setOf(ubuntuRoot),
            appPid = 1,
            known = mapOf(301 to "8888"), // startTime mismatch -> PID reuse ignored
        )

        val ownedPids = owned.map { it.pid }.toSet()
        assertEquals(setOf(101, 102, 103), ownedPids)
        assertFalse(201 in ownedPids)
        assertFalse(301 in ownedPids)
    }
}
