package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.ExecutionMode
import top.wkbin.taixu.runtime.privilege.PrivilegeInfo
import top.wkbin.taixu.runtime.privilege.ShellExecResult

class HostWriteVerifierTest {

    private class FakeReader(
        private val info: PrivilegeInfo,
        private val settingValues: MutableList<String?> = mutableListOf(),
        private val shellHandler: (String) -> ShellExecResult = { ShellExecResult(true, 0, "", "") },
    ) : HostWriteVerifier.HostStateReader {
        val commands = mutableListOf<String>()

        override suspend fun getPrivilegeInfo(): PrivilegeInfo = info

        override suspend fun executeShellCommand(command: String): ShellExecResult {
            commands += command
            return shellHandler(command)
        }

        override fun readSystemSetting(key: String): String? =
            if (settingValues.isEmpty()) null else if (settingValues.size == 1) settingValues.first() else settingValues.removeAt(0)
    }

    @Test
    fun `rejects non-whitelisted namespace without touching shell`() = runBlocking {
        val reader = FakeReader(
            info = PrivilegeInfo(mode = ExecutionMode.SHIZUKU, modeActive = true, shizukuAvailable = true, rootAvailable = false),
        )
        val evilArgs = buildJsonObject {
            put("namespace", "system; id #")
            put("key", "screen_brightness")
            put("value", "128")
        }

        assertNull(HostWriteVerifier.readBefore("settings_put", evilArgs, reader))
        val (verified, output) = HostWriteVerifier.verifyAfter("settings_put", evilArgs, reader, null, "raw")
        assertTrue(verified)
        assertEquals("raw", output)
        assertEquals(0, reader.commands.size)
    }

    @Test
    fun `proot system settings_put reads back via ContentResolver instead of shell`() = runBlocking {
        val reader = FakeReader(
            info = PrivilegeInfo(mode = ExecutionMode.PROOT, modeActive = true, shizukuAvailable = false, rootAvailable = false),
            settingValues = mutableListOf("80", "160"),
        )

        val args = buildJsonObject {
            put("namespace", "system")
            put("key", "screen_brightness")
            put("value", "160")
        }
        val before = HostWriteVerifier.readBefore("settings_put", args, reader)
        assertEquals("80", before)

        val (verified, output) = HostWriteVerifier.verifyAfter("settings_put", args, reader, before, "mode api")
        assertTrue(verified)
        assertTrue(output.contains("verified=true"))
        assertEquals(0, reader.commands.size)
    }

    @Test
    fun `uninstalled package returns null state instead of false enabled`() = runBlocking {
        val reader = FakeReader(
            info = PrivilegeInfo(mode = ExecutionMode.SHIZUKU, modeActive = true, shizukuAvailable = true, rootAvailable = false),
        )

        val args = buildJsonObject { put("package", "com.missing.app") }
        assertNull(HostWriteVerifier.readBefore("package_enable", args, reader))
    }
}
