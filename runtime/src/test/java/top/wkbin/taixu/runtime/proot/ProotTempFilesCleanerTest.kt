package top.wkbin.taixu.runtime.proot

import java.io.File
import java.nio.file.Files
import java.nio.file.SecureDirectoryStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotTempFilesCleanerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `prunes only dead proot pid directories or fails closed when SecureDirectoryStream unavailable`() {
        val tmpDir = tempFolder.newFolder("tmp")
        val supportsSecureStream = Files.newDirectoryStream(tmpDir.parentFile.toPath()).use {
            it is SecureDirectoryStream<*>
        }

        val deadDir = File(tmpDir, "proot-4242-aB12cD").apply {
            mkdirs()
            File(this, "nested").mkdirs()
            File(this, "nested/glue.sock").writeText("stale")
        }
        val liveDir = File(tmpDir, "proot-9999-Xy98Zw").apply {
            mkdirs()
            File(this, "keep.txt").writeText("alive")
        }
        val unrelated = File(tmpDir, "other-temp-dir").apply {
            mkdirs()
            File(this, "data").writeText("keep")
        }
        val badPidName = File(tmpDir, "proot-0-abc123").apply { mkdirs() }

        val result = ProotTempFilesCleaner.prune(tmpDir) { pid -> pid == 4242 }
        if (supportsSecureStream) {
            assertEquals(1, result.removed)
            assertFalse(result.incomplete)
            assertFalse(deadDir.exists())
        } else {
            assertEquals(0, result.removed)
            assertTrue(result.incomplete)
            assertTrue(deadDir.isDirectory)
        }
        assertTrue(liveDir.isDirectory && File(liveDir, "keep.txt").isFile)
        assertTrue(unrelated.isDirectory && File(unrelated, "data").isFile)
        assertTrue(badPidName.isDirectory)
    }

    @Test
    fun `keeps directory when pid check throws security or io exception`() {
        val tmpDir = tempFolder.newFolder("tmp-err")
        val dir = File(tmpDir, "proot-777-AbC123").apply { mkdirs() }
        val result = ProotTempFilesCleaner.prune(tmpDir) { _ ->
            throw SecurityException("proc hidden")
        }
        assertEquals(0, result.removed)
        assertTrue(dir.isDirectory)
    }
}
