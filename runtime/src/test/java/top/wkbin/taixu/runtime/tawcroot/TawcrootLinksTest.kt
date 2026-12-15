package top.wkbin.taixu.runtime.tawcroot

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TawcrootLinksTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun canCreateSymlinks(dir: File): Boolean = runCatching {
        val target = File(dir, ".probe_target").apply { writeText("ok") }
        val link = File(dir, ".probe_link")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        Files.deleteIfExists(link.toPath())
        Files.deleteIfExists(target.toPath())
        true
    }.getOrDefault(false)

    @Test
    fun `inspects and materializes proot l2s proxy symlinks while skipping dangling or escaped ones`() {
        val rootfs = tempFolder.newFolder("rootfs")
        assumeTrue("Host OS permits symlink creation", canCreateSymlinks(rootfs))

        val l2sDir = File(rootfs, ".l2s").apply { mkdirs() }
        val payload = File(l2sDir, "blob-123").apply { writeText("hardlink-content") }
        val outside = tempFolder.newFile("outside.txt").apply { writeText("secret") }

        val usrBin = File(rootfs, "usr/bin").apply { mkdirs() }
        val staleTmp = File(usrBin, ".tawc-mat-leftover.tmp").apply { writeText("interrupted") }
        val validLink = File(usrBin, "tool").toPath()
        val danglingLink = File(usrBin, "broken").toPath()
        val escapedLink = File(usrBin, "escaped").toPath()

        Files.createSymbolicLink(validLink, File(payload.absolutePath).toPath())
        Files.createSymbolicLink(danglingLink, File(l2sDir, "missing-blob").toPath())
        Files.createSymbolicLink(escapedLink, File("/.l2s/../../outside.txt").toPath())

        val audit = TawcrootLinks.inspectProxies(rootfs)
        assertEquals(3, audit.proxySymlinks)
        assertEquals(2, audit.danglingProxies)
        assertEquals(0, audit.unreadableDirs)

        val result = TawcrootLinks.materializeProxies(rootfs)
        assertEquals(1, result.materialized)
        assertEquals(2, result.skipped)
        assertEquals(2, result.missingObjects)
        assertEquals(1, result.cleanedTemps)
        assertFalse(staleTmp.exists())
        assertFalse(Files.isSymbolicLink(validLink))
        assertTrue(Files.isRegularFile(validLink))
        assertEquals("hardlink-content", validLink.toFile().readText())
    }
}
