package top.wkbin.taixu.runtime.prefetch

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.rootfs.RootfsValidator

class SandboxBootPrefetcherTest {
    @Test
    fun `warms host and guest hot binaries once per distro and enforces path containment`() {
        val tempRoot = Files.createTempDirectory("boot-prefetch-test").toFile()
        try {
            val ctx = PrefetchTestContext(tempRoot)
            val paths = RuntimePathManager(ctx, RootfsValidator(ElfInspector()))

            paths.bundledProotFile.apply {
                parentFile?.mkdirs()
                writeBytes(fakeAarch64Elf(totalSize = 8_192))
            }
            paths.bundledProotLoaderFile.writeBytes(fakeAarch64Elf(totalSize = 4_096))

            val rootfs = paths.rootfsDir("ubuntu")
            File(rootfs, "etc/os-release").apply {
                parentFile?.mkdirs()
                writeText("ID=ubuntu\n")
            }
            val interpPath = "/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1"
            File(rootfs, "lib/aarch64-linux-gnu/ld-linux-aarch64.so.1").apply {
                parentFile?.mkdirs()
                writeBytes(fakeAarch64Elf(totalSize = 6_144))
            }
            File(rootfs, "bin/bash").apply {
                parentFile?.mkdirs()
                writeBytes(fakeAarch64Elf(totalSize = 12_288, interpreter = interpPath))
            }
            File(rootfs, "bin/sh").apply {
                parentFile?.mkdirs()
                writeBytes(fakeAarch64Elf(totalSize = 4_096, interpreter = interpPath))
            }
            paths.rootfsInstalledMarker("ubuntu").apply {
                parentFile?.mkdirs()
                writeText("rootfs-version=1\n")
            }

            val customTool = File(paths.taixuToolsDir("ubuntu"), "node/bin/node").apply {
                parentFile?.mkdirs()
                writeBytes(fakeAarch64Elf(totalSize = 4_096))
            }
            val outsideSecret = File(tempRoot, "outside.secret").apply {
                writeText("should-never-be-recorded")
            }

            assertTrue(paths.isDistroInstalled("ubuntu"))

            val prefetcher = SandboxBootPrefetcher(paths)
            prefetcher.recordHotPaths(
                "ubuntu",
                listOf(
                    "opt/taixu/tools/node/bin/node",
                    "../../../outside.secret",
                    "bad\u0000entry",
                ),
            )

            val manifestContent = prefetcher.manifestFile("ubuntu").readText()
            assertTrue(manifestContent.contains("opt/taixu/tools/node/bin/node"))
            assertFalse(manifestContent.contains("outside.secret"))
            assertTrue(customTool.isFile && outsideSecret.isFile)

            val first = prefetcher.prefetchOnce("ubuntu")
            assertFalse(first.skippedAlreadyWarm)
            assertEquals("ubuntu", first.target)
            assertEquals(6, first.warmedFiles)
            assertEquals(8_192L + 4_096L + 6_144L + 12_288L + 4_096L + 4_096L, first.warmedBytes)

            val second = prefetcher.prefetchOnce("ubuntu")
            assertTrue(second.skippedAlreadyWarm)
            assertEquals(0, second.warmedFiles)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun fakeAarch64Elf(totalSize: Int, interpreter: String? = null): ByteArray {
        val bytes = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x7f.toByte())
        buf.put('E'.code.toByte())
        buf.put('L'.code.toByte())
        buf.put('F'.code.toByte())
        buf.put(4, 2.toByte()) // ELFCLASS64
        buf.put(5, 1.toByte()) // ELFDATA2LSB
        buf.putShort(18, ElfInspector.EM_AARCH64.toShort())
        if (interpreter != null) {
            val interpBytes = (interpreter + "\u0000").toByteArray(Charsets.UTF_8)
            val phoff = 64L
            val interpOffset = 128L
            buf.putLong(32, phoff)
            buf.putShort(54, 56.toShort())
            buf.putShort(56, 1.toShort())
            buf.putInt(64, 3) // PT_INTERP
            buf.putLong(64 + 8, interpOffset)
            buf.putLong(64 + 32, interpBytes.size.toLong())
            System.arraycopy(interpBytes, 0, bytes, interpOffset.toInt(), interpBytes.size)
        }
        return bytes
    }

    private class PrefetchTestContext(private val root: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply {
            nativeLibraryDir = File(root, "lib").apply { mkdirs() }.path
        }
    }
}
