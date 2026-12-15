package top.wkbin.taixu.runtime.provider

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaiXuDocumentPathsTest {
    @Test
    fun `resolves workspace writable and trajectories read-only while blocking traversal`() {
        val appFilesDir = Files.createTempDirectory("taixu-docs-test").toFile()
        try {
            val projectFile = File(appFilesDir, "linux-runtime/workspace/demo/main.py").apply {
                parentFile?.mkdirs()
                writeText("print('hi')")
            }
            val traceFile = File(appFilesDir, "phone-trajectories/default/1700.jsonl").apply {
                parentFile?.mkdirs()
                writeText("{}\n")
            }

            val paths = TaiXuDocumentPaths(appFilesDir)
            assertEquals(TaiXuDocumentPaths.ResolvedDoc.VirtualRoot, paths.resolve("root"))

            val resolvedPy = paths.resolve("workspace/demo/main.py") as TaiXuDocumentPaths.ResolvedDoc.Entry
            assertEquals(projectFile.canonicalFile, resolvedPy.file)
            assertTrue(resolvedPy.domain.writable)
            assertFalse(resolvedPy.isDomainRoot)

            val resolvedTrace = paths.resolve("trajectories/default/1700.jsonl") as TaiXuDocumentPaths.ResolvedDoc.Entry
            assertEquals(traceFile.canonicalFile, resolvedTrace.file)
            assertFalse(resolvedTrace.domain.writable)
            assertTrue(paths.isChildDocument("trajectories", "trajectories/default/1700.jsonl"))
            assertTrue(paths.isChildDocument("root", "workspace/demo/main.py"))
            assertFalse(paths.isChildDocument("workspace", "trajectories/default/1700.jsonl"))

            for (malicious in listOf(
                "workspace/../phone-trajectories/default/1700.jsonl",
                "workspace/demo/../../logs",
                "noBackupFilesDir/gui-secrets.enc",
                "workspace/bad\u0000name",
            )) {
                var rejected = false
                try {
                    paths.resolve(malicious)
                } catch (_: Exception) {
                    rejected = true
                }
                assertTrue("Expected traversal rejection for $malicious", rejected)
            }

            assertEquals("report_1.txt", paths.sanitizeChildName("  report_1.txt "))

            // 开启维护模式后动态开放 rootfs 可写域，关闭后立即拦截访问
            val rootfsFile = File(appFilesDir, "linux-runtime/distros/ubuntu/rootfs/etc/hosts").apply {
                parentFile?.mkdirs()
                writeText("127.0.0.1 localhost\n")
            }
            RootfsMaintenanceState.enter(appFilesDir, "ubuntu")
            assertTrue(paths.domains.any { it.key == TaiXuDocumentPaths.DOMAIN_ROOTFS })
            val resolvedRootfs = paths.resolve("rootfs/etc/hosts") as TaiXuDocumentPaths.ResolvedDoc.Entry
            assertEquals(rootfsFile.canonicalFile, resolvedRootfs.file)
            assertTrue(resolvedRootfs.domain.writable)

            RootfsMaintenanceState.exit(appFilesDir)
            assertFalse(paths.domains.any { it.key == TaiXuDocumentPaths.DOMAIN_ROOTFS })
            var blockedAfterExit = false
            try {
                paths.resolve("rootfs/etc/hosts")
            } catch (_: SecurityException) {
                blockedAfterExit = true
            }
            assertTrue("Expected rootfs domain lock after exiting maintenance mode", blockedAfterExit)
        } finally {
            RootfsMaintenanceState.exit(appFilesDir)
            appFilesDir.deleteRecursively()
        }
    }
}
