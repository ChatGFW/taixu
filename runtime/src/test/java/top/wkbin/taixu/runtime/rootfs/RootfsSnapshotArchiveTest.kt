package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RuntimePathManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RootfsSnapshotArchiveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildAarch64ElfWithInterp(interpreter: String?): ByteArray {
        val interpBytes = interpreter?.let { (it + "\u0000").toByteArray(Charsets.UTF_8) }
        val phnum = if (interpBytes != null) 1 else 0
        val phoff = 64L
        val interpOffset = 64L + phnum * 56L
        val total = (interpOffset + (interpBytes?.size ?: 0)).toInt()
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0x7f.toByte())
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2.toByte()) // ELFCLASS64
        buf.put(5, 1.toByte()) // ELFDATA2LSB
        buf.putShort(18, ElfInspector.EM_AARCH64.toShort())
        buf.putLong(32, phoff)
        buf.putShort(54, 56)
        buf.putShort(56, phnum.toShort())
        if (interpBytes != null) {
            val ph = 64
            buf.putInt(ph + 0, 3) // PT_INTERP
            buf.putLong(ph + 8, interpOffset)
            buf.putLong(ph + 32, interpBytes.size.toLong())
            interpBytes.forEachIndexed { idx, b -> buf.put(interpOffset.toInt() + idx, b) }
        }
        return buf.array()
    }

    private fun installMinimalDistro(pm: RuntimePathManager, distroId: String) {
        pm.ensureDistroDirectories(distroId)
        val rootfs = pm.rootfsDir(distroId)
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/os-release").writeText("ID=$distroId\nPRETTY_NAME=$distroId Test\n")
        File(rootfs, "bin").mkdirs()
        File(rootfs, "lib").mkdirs()
        val sh = File(rootfs, "bin/sh")
        sh.writeBytes(buildAarch64ElfWithInterp("/lib/ld-linux-aarch64.so.1"))
        sh.setExecutable(true)
        val ld = File(rootfs, "lib/ld-linux-aarch64.so.1")
        ld.writeBytes(buildAarch64ElfWithInterp(null))
        ld.setExecutable(true)

        // 添加长路径(>110字符)自定义工具配置及虚拟噪声目录
        val longDir = File(rootfs, "opt/custom-tools/very-long-toolchain-directory-name-0123456789/sub-module-abcdefghijklmnopqrstuvwxyz/bin")
        longDir.mkdirs()
        File(longDir, "my-cli").writeText("#!/bin/sh\necho ok\n")
        File(rootfs, "proc/fake_pid").apply { parentFile?.mkdirs(); writeText("noise") }
        File(pm.homeDir(distroId), ".bashrc").apply {
            parentFile?.mkdirs()
            writeText("export TAIXU_CLONED=yes\n")
        }
        pm.rootfsInstalledMarker(distroId).apply { parentFile?.mkdirs() }.writeText("rootfs-version=1.0.0\nrootfs-digest=sha256:abc\n")
    }

    @Test
    fun `export inspect import and clone preserve rootfs long paths home dir and reject tampered sha`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.applicationInfo.nativeLibraryDir = tempFolder.newFolder("native_libs").absolutePath
        val logger = AppLogger(context, SensitiveDataRedactor { it })
        val pm = RuntimePathManager(context, RootfsValidator(ElfInspector()))
        pm.baseDir.deleteRecursively()
        pm.ensureDirectories()
        installMinimalDistro(pm, "ubuntu")

        val archiveMgr = RootfsSnapshotArchive(
            pathManager = pm,
            tarStreamExtractor = TarStreamExtractor(logger),
            rootfsValidator = RootfsValidator(ElfInspector()),
            logger = logger,
        )

        // 1. 导出 GZIP 快照并快速读取头部 manifest
        val exported = archiveMgr.exportSnapshot("ubuntu", compression = SnapshotCompression.GZIP, includeHome = true)
        assertTrue(exported is AppResult.Success)
        val result = (exported as AppResult.Success).data
        assertTrue(result.archiveFile.isFile)
        assertTrue(result.archiveBytes > 0L)
        assertTrue(archiveMgr.listSnapshots().any { it.file == result.archiveFile && it.expectedSha256 == result.archiveSha256 })

        val inspected = archiveMgr.inspectSnapshot(result.archiveFile)
        assertNotNull(inspected)
        assertEquals("ubuntu", inspected!!.distroId)
        assertEquals("1.0.0", inspected.rootfsVersion)
        assertTrue(inspected.includesHome)

        // 2. 错误 SHA256 应被导入拒绝
        val tampered = archiveMgr.importSnapshot(result.archiveFile, "debian", expectedSha256 = "0".repeat(64))
        assertTrue(tampered is AppResult.Failure)

        // 3. 正确导入到 debian，验证长路径、主目录和虚拟挂载排除（无 proc/fake_pid）
        val imported = archiveMgr.importSnapshot(result.archiveFile, "debian")
        assertTrue(imported is AppResult.Success)
        val debianRoot = pm.rootfsDir("debian")
        assertTrue(
            File(
                debianRoot,
                "opt/custom-tools/very-long-toolchain-directory-name-0123456789/sub-module-abcdefghijklmnopqrstuvwxyz/bin/my-cli",
            ).isFile,
        )
        assertTrue(!File(debianRoot, "proc/fake_pid").exists())
        assertEquals("export TAIXU_CLONED=yes\n", File(pm.homeDir("debian"), ".bashrc").readText())

        // 4. 直接 XZ 导出与 cloneDistro
        val xzFile = File(tempFolder.newFolder("xz_out"), "ubuntu.tar.xz")
        val xzRes = archiveMgr.exportSnapshot("ubuntu", outputFile = xzFile, compression = SnapshotCompression.XZ, includeHome = false)
        assertTrue(xzRes is AppResult.Success)
        assertEquals("ubuntu", archiveMgr.inspectSnapshot(xzFile)?.distroId)

        val cloned = archiveMgr.cloneDistro("ubuntu", "kali", includeHome = true)
        assertTrue(cloned is AppResult.Success)
        assertTrue(pm.isDistroInstalled("kali"))
        assertEquals("export TAIXU_CLONED=yes\n", File(pm.homeDir("kali"), ".bashrc").readText())
    }
}
