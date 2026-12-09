package top.wkbin.taixu.runtime.proot

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotL2sMigratorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun symlinkSupported(): Boolean {
        val probeDir = tempFolder.newFolder("sym-probe")
        val target = File(probeDir, "target").apply { writeText("ok") }.toPath()
        val link = File(probeDir, "link").toPath()
        return runCatching { Files.createSymbolicLink(link, target); true }.getOrDefault(false)
    }

    private fun createL2sChain(
        rootfs: File,
        storedName: String,
        content: String,
        linkPaths: List<String>,
    ) {
        val store = File(rootfs, ".l2s").apply { mkdirs() }
        val stem = storedName.substringBeforeLast('.')
        val intermediate = File(store, stem).toPath()
        val stored = File(store, storedName).apply { writeText(content) }.toPath()
        if (!Files.exists(intermediate, LinkOption.NOFOLLOW_LINKS)) {
            Files.createSymbolicLink(intermediate, intermediate.parent.relativize(stored))
        }
        for (relPath in linkPaths) {
            val linkFile = File(rootfs, relPath).apply { parentFile?.mkdirs() }.toPath()
            Files.deleteIfExists(linkFile)
            Files.createSymbolicLink(linkFile, linkFile.parent.relativize(intermediate))
        }
    }

    @Test
    fun `materializes multi-name l2s chains preserves bind targets and resumes after interruption`() {
        assumeTrue("Host OS does not allow symlink creation", symlinkSupported())
        val rootfs = tempFolder.newFolder("rootfs")
        val procBind = File(rootfs, "proc/kept").apply { parentFile?.mkdirs(); writeText("bind") }
        // 在绑定目录内放一个伪链接，确认不会被遍历改动
        createL2sChain(
            rootfs = rootfs,
            storedName = ".l2s.foo0001.0002",
            content = "shared-binary-body",
            linkPaths = listOf("usr/bin/a", "usr/bin/b"),
        )
        createL2sChain(
            rootfs = rootfs,
            storedName = ".l2s.bar0002.0002",
            content = "second-file-body",
            linkPaths = listOf("etc/x.conf", "etc/y.conf"),
        )

        // 人为制造第一次在第 2 次 rename 前崩溃，验证临时文件与幂等续跑
        val flushes = AtomicInteger(0)
        var renames = 0
        runCatching {
            ProotL2sMigrator(
                rootfs = rootfs,
                flush = { flushes.incrementAndGet() },
                freeBytes = { 512L shl 20 },
                guestBinds = listOf("/proc"),
            ).run(beforeRename = {
                renames++
                if (renames == 2) throw RuntimeException("simulated crash mid-migration")
            })
        }
        assertTrue(flushes.get() >= 1)

        val resumed = ProotL2sMigrator(
            rootfs = rootfs,
            flush = { flushes.incrementAndGet() },
            freeBytes = { 512L shl 20 },
            guestBinds = listOf("/proc"),
        ).run() as ProotL2sMigrator.Result.Done

        assertTrue(resumed.materializedLinks >= 2)
        listOf("usr/bin/a", "usr/bin/b").forEach { rel ->
            val p = File(rootfs, rel).toPath()
            assertTrue(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
            assertFalse(Files.isSymbolicLink(p))
            assertEquals("shared-binary-body", p.toFile().readText())
        }
        listOf("etc/x.conf", "etc/y.conf").forEach { rel ->
            val p = File(rootfs, rel).toPath()
            assertTrue(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
            assertEquals("second-file-body", p.toFile().readText())
        }
        assertEquals(0, ProotL2sMigrator.inspectStore(rootfs).entryCount)
        assertTrue(procBind.isFile)
    }

    @Test
    fun `aborts when free space is insufficient before touching links`() {
        assumeTrue("Host OS does not allow symlink creation", symlinkSupported())
        val rootfs = tempFolder.newFolder("rootfs_low_space")
        createL2sChain(
            rootfs = rootfs,
            storedName = ".l2s.big0001.0002",
            content = "payload",
            linkPaths = listOf("usr/bin/one", "usr/bin/two"),
        )

        val res = ProotL2sMigrator(
            rootfs = rootfs,
            freeBytes = { 1024L }, // 低于 MARGIN_BYTES
        ).run()

        assertTrue(res is ProotL2sMigrator.Result.NotEnoughSpace)
        assertTrue(Files.isSymbolicLink(File(rootfs, "usr/bin/one").toPath()))
        assertTrue(Files.isSymbolicLink(File(rootfs, "usr/bin/two").toPath()))
    }

    @Test
    fun `within subtree mode copies only targeted files without removing store backing`() {
        assumeTrue("Host OS does not allow symlink creation", symlinkSupported())
        val rootfs = tempFolder.newFolder("rootfs_within")
        createL2sChain(
            rootfs = rootfs,
            storedName = ".l2s.cfg0001.0002",
            content = "cfg-v1",
            linkPaths = listOf("etc/sub/a.conf", "usr/share/b.conf"),
        )

        val result = ProotL2sMigrator(
            rootfs = rootfs,
            within = File(rootfs, "etc/sub"),
            freeBytes = { 512L shl 20 },
        ).run() as ProotL2sMigrator.Result.Done

        assertEquals(1, result.materializedLinks)
        assertEquals(0, result.removedOrphans)
        assertTrue(Files.isRegularFile(File(rootfs, "etc/sub/a.conf").toPath(), LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.isSymbolicLink(File(rootfs, "usr/share/b.conf").toPath()))
        assertTrue(File(rootfs, ".l2s/.l2s.cfg0001.0002").isFile)
    }

    @Test
    fun `inspectStore detects symlinked store hazard without following it`() {
        assumeTrue("Host OS does not allow symlink creation", symlinkSupported())
        val rootfs = tempFolder.newFolder("rootfs_hazard")
        val externalDir = tempFolder.newFolder("external")
        File(externalDir, "secret.txt").writeText("do-not-delete")
        Files.createSymbolicLink(File(rootfs, ".l2s").toPath(), externalDir.toPath())

        val summary = ProotL2sMigrator.inspectStore(rootfs)
        assertTrue(summary.present)
        assertTrue(summary.isSymlinkHazard)

        val runRes = ProotL2sMigrator(rootfs = rootfs).run() as ProotL2sMigrator.Result.Done
        assertEquals(0, runRes.materializedLinks)
        assertTrue(File(externalDir, "secret.txt").isFile)
    }

    @Test
    fun `inspectStore reports regular store entries bytes and leftover temps without symlinks`() {
        val rootfs = tempFolder.newFolder("rootfs_regular")
        val missing = ProotL2sMigrator.inspectStore(rootfs)
        assertFalse(missing.present)

        val store = File(rootfs, ".l2s").apply { mkdirs() }
        File(store, ".l2s.orphan0001.0001").writeBytes(ByteArray(32) { 7 })
        File(store, ".l2s.orphan0002.0002").writeBytes(ByteArray(64) { 9 })
        val staleTmp = File(rootfs, "usr/bin/${ProotL2sMigrator.TEMP_PREFIX}0123456789abcdef.tmp").apply {
            parentFile?.mkdirs()
            writeText("partial-copy")
        }

        val summary = ProotL2sMigrator.inspectStore(rootfs)
        assertTrue(summary.present)
        assertFalse(summary.isSymlinkHazard)
        assertEquals(2, summary.entryCount)
        assertEquals(96L, summary.totalBytes)
        assertEquals(1, summary.leftoverTempCount)
        assertTrue(staleTmp.isFile)
    }

    @Test
    fun `run cleans leftover temp files and prunes orphaned backing entries`() {
        val rootfs = tempFolder.newFolder("rootfs_cleanup")
        val store = File(rootfs, ".l2s").apply { mkdirs() }
        val orphanA = File(store, ".l2s.stale0001.0001").apply { writeBytes(ByteArray(100) { 1 }) }
        val orphanB = File(store, ".l2s.stale0002.0001").apply { writeBytes(ByteArray(200) { 2 }) }
        val staleTmp = File(rootfs, "etc/${ProotL2sMigrator.TEMP_PREFIX}fedcba9876543210.tmp").apply {
            parentFile?.mkdirs()
            writeText("interrupted-tmp")
        }
        val keepRealFile = File(rootfs, "etc/hosts").apply { writeText("127.0.0.1 localhost") }

        val res = ProotL2sMigrator(rootfs = rootfs, freeBytes = { 512L shl 20 }).run()
            as ProotL2sMigrator.Result.Done

        assertEquals(0, res.materializedLinks)
        assertEquals(2, res.removedOrphans)
        assertEquals(300L, res.reclaimedBytes)
        assertFalse(staleTmp.exists())
        assertFalse(orphanA.exists())
        assertFalse(orphanB.exists())
        assertTrue(keepRealFile.isFile)
    }
}
