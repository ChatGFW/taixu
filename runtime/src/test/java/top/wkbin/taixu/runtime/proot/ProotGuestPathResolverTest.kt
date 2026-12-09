package top.wkbin.taixu.runtime.proot

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotGuestPathResolverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolves bind mounts rootfs paths and clamps dotdot within guest root`() {
        val base = tempFolder.newFolder("runtime")
        val rootfs = File(base, "rootfs").apply { mkdirs() }
        val workspace = File(base, "workspace").apply { mkdirs() }
        val home = File(base, "home").apply { mkdirs() }
        val opt = File(base, "opt").apply { mkdirs() }
        val sdcard = File(base, "sdcard").apply { mkdirs() }

        val etcHosts = File(rootfs, "etc/hosts").apply { parentFile!!.mkdirs(); writeText("127.0.0.1 localhost") }
        val mainKt = File(workspace, "src/Main.kt").apply { parentFile!!.mkdirs(); writeText("fun main() {}") }
        val bashrc = File(home, ".bashrc").apply { writeText("export PATH=/usr/bin") }
        val optCfg = File(opt, "conf.json").apply { writeText("{}") }
        val photo = File(sdcard, "DCIM/a.jpg").apply { parentFile!!.mkdirs(); writeText("jpg") }

        val layout = ProotGuestPathResolver.MountLayout(
            rootfsDir = rootfs,
            workspaceDir = workspace,
            homeDir = home,
            optDir = opt,
            sharedStorageRoot = sdcard,
        )

        assertEquals(etcHosts.canonicalPath, ProotGuestPathResolver.resolve(layout, "/../../../etc/./hosts")?.canonicalPath)
        assertEquals(mainKt.canonicalPath, ProotGuestPathResolver.resolve(layout, "/workspace/src/Main.kt")?.canonicalPath)
        assertEquals(bashrc.canonicalPath, ProotGuestPathResolver.resolve(layout, "/root/.bashrc")?.canonicalPath)
        assertEquals(optCfg.canonicalPath, ProotGuestPathResolver.resolve(layout, "/opt/taixu/conf.json")?.canonicalPath)
        assertEquals(photo.canonicalPath, ProotGuestPathResolver.resolve(layout, "/sdcard/DCIM/a.jpg")?.canonicalPath)

        // Directories, missing files, and relative inputs are rejected
        assertNull(ProotGuestPathResolver.resolve(layout, "/workspace/src"))
        assertNull(ProotGuestPathResolver.resolve(layout, "/workspace/missing.txt"))
        assertNull(ProotGuestPathResolver.resolve(layout, "relative/Main.kt"))
    }

    @Test
    fun `follows symlinks up to limit and blocks shared storage escape`() {
        val base = tempFolder.newFolder("symtest")
        val rootfs = File(base, "rootfs").apply { mkdirs() }
        val sdcard = File(base, "sdcard").apply { mkdirs() }
        val secretFile = File(rootfs, "etc/secret").apply { parentFile!!.mkdirs(); writeText("top-secret") }
        val linkTarget = File(rootfs, "usr/share/doc/readme.txt").apply { parentFile!!.mkdirs(); writeText("readme") }
        val sdcardFile = File(sdcard, "notes/ok.txt").apply { parentFile!!.mkdirs(); writeText("public-note") }

        val layout = ProotGuestPathResolver.MountLayout(
            rootfsDir = rootfs,
            sharedStorageRoot = sdcard,
        )

        val fakeLinks = mapOf(
            File(rootfs, "bin/doc").canonicalPath to "../usr/share/doc",
            File(rootfs, "bin/abs_doc").canonicalPath to "/usr/share/doc/readme.txt",
            File(rootfs, "bin/loop_a").canonicalPath to "/bin/loop_b",
            File(rootfs, "bin/loop_b").canonicalPath to "/bin/loop_a",
            File(sdcard, "leak_abs").canonicalPath to "/etc/secret",
            File(sdcard, "sub/leak_rel").canonicalPath to "../../etc/secret",
            File(sdcard, "good_rel").canonicalPath to "notes/ok.txt",
        )
        val readLink: (File) -> String? = { file -> fakeLinks[file.canonicalPath] }

        // Relative symlink in rootfs
        val viaRel = ProotGuestPathResolver.resolve(layout, "/bin/doc/readme.txt", readLink)
        assertNotNull(viaRel)
        assertEquals(linkTarget.canonicalPath, viaRel!!.canonicalPath)

        // Guest-absolute symlink in rootfs
        val viaAbs = ProotGuestPathResolver.resolve(layout, "/bin/abs_doc", readLink)
        assertEquals(linkTarget.canonicalPath, viaAbs?.canonicalPath)

        // Cyclic symlinks exceeding MAX_LINKS return null
        assertNull(ProotGuestPathResolver.resolve(layout, "/bin/loop_a", readLink))

        // Shared storage symlinks escaping into rootfs are blocked
        assertTrueSecretExists(secretFile)
        assertNull(ProotGuestPathResolver.resolve(layout, "/sdcard/leak_abs", readLink))
        assertNull(ProotGuestPathResolver.resolve(layout, "/sdcard/sub/leak_rel", readLink))

        // Relative symlink staying inside sdcard succeeds
        val okSdcard = ProotGuestPathResolver.resolve(layout, "/sdcard/good_rel", readLink)
        assertEquals(sdcardFile.canonicalPath, okSdcard?.canonicalPath)
    }

    private fun assertTrueSecretExists(file: File) {
        assertEquals("top-secret", file.readText())
    }
}
