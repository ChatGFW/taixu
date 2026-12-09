package top.wkbin.taixu.runtime.tawcroot

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.wkbin.taixu.core.model.ExecutionMode
import top.wkbin.taixu.core.model.StorageMountBinding
import top.wkbin.taixu.runtime.EnvironmentResolver
import top.wkbin.taixu.runtime.backend.ModeBackendSelector
import top.wkbin.taixu.runtime.droidspaces.DroidspacesCommandBuilder
import top.wkbin.taixu.runtime.proot.ProotCommandBuilder
import top.wkbin.taixu.runtime.shell.SessionConfig
import top.wkbin.taixu.runtime.shell.ShellCommand

class TawcrootCommandBuilderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `availability reports API_TOO_OLD NOT_BUNDLED and READY accurately`() {
        val libDir = tempFolder.newFolder("libs")
        assertEquals(TawcrootAvailability.Status.API_TOO_OLD, TawcrootAvailability.check(libDir.absolutePath, apiLevel = 28))
        assertEquals(TawcrootAvailability.Status.NOT_BUNDLED, TawcrootAvailability.check(libDir.absolutePath, apiLevel = 29))

        File(libDir, TawcrootAvailability.LIBRARY_NAME).writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        assertEquals(TawcrootAvailability.Status.READY, TawcrootAvailability.check(libDir.absolutePath, apiLevel = 29))
    }

    @Test
    fun `builds tawcroot argv without PROOT env and falls back to proot when unsupported`() {
        val envResolver = EnvironmentResolver()
        val prootBuilder = ProotCommandBuilder(envResolver)
        val libDir = tempFolder.newFolder("native")
        val tawcBin = File(libDir, TawcrootAvailability.LIBRARY_NAME).apply { writeBytes(ByteArray(128) { 1 }) }
        val prootBin = File(libDir, "libproot.so").apply { writeBytes(ByteArray(128) { 1 }) }

        val distroRoot = tempFolder.newFolder("ubuntu")
        val rootfs = File(distroRoot, "rootfs").apply { mkdirs() }
        val workspace = File(distroRoot, "workspace").apply { mkdirs() }
        val devViewCalls = mutableListOf<TawcrootDevView.Spec>()

        val tawcBuilder = TawcrootCommandBuilder.forTest(
            prootFallback = prootBuilder,
            environmentResolver = envResolver,
            nativeLibraryDirProvider = { libDir.absolutePath },
            apiLevelProvider = { 34 },
            devViewEnsure = { spec -> devViewCalls += spec; true },
        )

        val argv = tawcBuilder.build(
            prootBinary = prootBin,
            rootfsDir = rootfs,
            workspaceDir = workspace,
            command = ShellCommand(
                commandLine = "npm --version",
                workingDirectory = "/workspace",
                environment = mapOf("PROOT_NO_SECCOMP" to "1", "CUSTOM_KEY" to "val"),
            ),
        )
        assertEquals(tawcBin.absolutePath, argv.first())
        assertTrue(argv.contains("-s"))
        assertTrue(argv.contains("-r"))
        assertTrue(argv.any { it.endsWith(":/dev") })
        assertTrue(argv.any { it.endsWith(":/dev/shm") })
        assertEquals(1, devViewCalls.size)
        val payload = argv.last()
        assertTrue(payload.contains("CUSTOM_KEY"))
        assertFalse(payload.contains("PROOT_NO_SECCOMP"))

        // Interactive nativePty=true omits -s so controlling TTY stays attached
        val interactiveArgv = tawcBuilder.buildInteractive(
            prootBinary = prootBin,
            rootfsDir = rootfs,
            workspaceDir = workspace,
            config = SessionConfig(commandLine = "bash -i"),
            nativePty = true,
        )
        assertEquals(tawcBin.absolutePath, interactiveArgv.first())
        assertFalse(interactiveArgv.contains("-s"))

        // dev-view failure forces seamless fallback to PRoot
        val devFailBuilder = TawcrootCommandBuilder.forTest(
            prootFallback = prootBuilder,
            environmentResolver = envResolver,
            nativeLibraryDirProvider = { libDir.absolutePath },
            apiLevelProvider = { 34 },
            devViewEnsure = { false },
        )
        val devFailArgv = devFailBuilder.build(
            prootBinary = prootBin,
            rootfsDir = rootfs,
            workspaceDir = workspace,
            command = ShellCommand("ls"),
        )
        assertEquals(prootBin.absolutePath, devFailArgv.first())

        // API < 29 forces seamless fallback to PRoot
        val oldApiBuilder = TawcrootCommandBuilder.forTest(
            prootFallback = prootBuilder,
            environmentResolver = envResolver,
            nativeLibraryDirProvider = { libDir.absolutePath },
            apiLevelProvider = { 28 },
        )
        val oldArgv = oldApiBuilder.build(prootBin, rootfs, workspace, command = ShellCommand("id"))
        assertEquals(prootBin.absolutePath, oldArgv.first())
    }

    @Test
    fun `ModeBackendSelector routes ROOT+Droidspaces over tawcroot over proot`() = runBlocking {
        val env = EnvironmentResolver()
        val proot = ProotCommandBuilder(env)
        val droid = DroidspacesCommandBuilder(env)
        val tawc = TawcrootCommandBuilder.forTest(proot, env, { null })
        val modes = MutableStateFlow(ExecutionMode.PROOT)
        val containerOn = MutableStateFlow(false)
        val tawcOn = MutableStateFlow(false)

        val selector = ModeBackendSelector(proot, droid, modes, containerOn, tawc, tawcOn)
        assertSame(proot, selector.active())

        tawcOn.value = true
        assertSame(tawc, selector.active())

        modes.value = ExecutionMode.SHIZUKU
        assertSame(tawc, selector.active())

        modes.value = ExecutionMode.ROOT
        assertSame(tawc, selector.active())

        containerOn.value = true
        assertSame(droid, selector.active())
    }
}
