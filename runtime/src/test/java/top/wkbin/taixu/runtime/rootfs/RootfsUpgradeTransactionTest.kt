package top.wkbin.taixu.runtime.rootfs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.common.files.SafeFileTree
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RuntimePathManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RootfsUpgradeTransactionTest {

    private fun newPathManager(distroId: String = "ubuntu"): RuntimePathManager {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        ctx.applicationInfo.nativeLibraryDir = ctx.filesDir.absolutePath
        val pm = RuntimePathManager(
            context = ctx,
            rootfsValidator = RootfsValidator(ElfInspector()),
        )
        SafeFileTree.delete(pm.distroDir(distroId))
        pm.ensureDirectories()
        return pm
    }

    private fun newTx(pm: RuntimePathManager): RootfsUpgradeTransaction =
        RootfsUpgradeTransaction(
            pm,
            AppLogger(
                ApplicationProvider.getApplicationContext(),
                SensitiveDataRedactor { it },
            ),
        )

    @Test
    fun recoversInterruptedSwappedUpdateByRollingBackToPrevious() {
        val distro = "ubuntu"
        val pm = newPathManager(distro)
        val tx = newTx(pm)

        val liveRoot = pm.rootfsDir(distro).apply { mkdirs() }
        File(liveRoot, "version.txt").writeText("v1")
        tx.commit(distro, "v1", "sha-v1")

        tx.beginPreparing(distro)
        val staging = pm.stagingRootfsDir(distro).apply { mkdirs() }
        File(staging, "version.txt").writeText("v2")
        tx.swapRootfs(distro, staging, retainBackup = true, version = "v2", digest = "sha-v2")

        assertEquals("v2", File(pm.rootfsDir(distro), "version.txt").readText())
        assertTrue(pm.rootfsPreviousDir(distro).isDirectory)

        // 模拟在 healthCheck 之前进程被强杀 -> 启动恢复应回滚到 v1
        tx.recoverIfInterrupted(distro)
        assertEquals("v1", File(pm.rootfsDir(distro), "version.txt").readText())
        assertFalse(pm.rootfsPreviousDir(distro).exists())
        assertFalse(pm.rootfsUpdatePendingMarker(distro).exists())
    }

    @Test
    fun crashAfterCommittedDoesNotRollbackCommittedRootfs() {
        val distro = "ubuntu"
        val pm = newPathManager(distro)
        val tx = newTx(pm)

        val liveRoot = pm.rootfsDir(distro).apply { mkdirs() }
        File(liveRoot, "version.txt").writeText("v1")

        val staging = pm.stagingRootfsDir(distro).apply { mkdirs() }
        File(staging, "version.txt").writeText("v2")
        tx.swapRootfs(distro, staging, retainBackup = true, version = "v2", digest = "sha-v2")

        // 先写入已提交与 committed 阶段，模拟删除旧备份前进程被杀的残留目录
        tx.writeAtomicSynced(pm.rootfsInstalledMarker(distro), "rootfs-version=v2\nrootfs-digest=sha-v2\n")
        val txFile = File(pm.metadataDir(distro), "rootfs.tx.json")
        txFile.parentFile?.mkdirs()
        txFile.writeText("""{"phase":"committed","version":"v2","digest":"sha-v2"}""")
        assertTrue(pm.rootfsPreviousDir(distro).isDirectory)

        tx.recoverIfInterrupted(distro)
        assertEquals("v2", File(pm.rootfsDir(distro), "version.txt").readText())
        assertFalse(pm.rootfsPreviousDir(distro).exists())
        assertFalse(txFile.exists())
    }
}
