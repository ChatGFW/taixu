package top.wkbin.taixu.runtime

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.BuiltinPluginBundles
import top.wkbin.taixu.runtime.doctor.ToolchainRepairer

class AptSelfHealScriptTest {
    @Test
    fun `taixu-apt script passes shell syntax check and enforces self heal flags`() {
        val scriptFile = Files.createTempFile("taixu-apt", ".sh").toFile()
        try {
            scriptFile.writeText(AptSelfHealScript.SCRIPT)
            val process = ProcessBuilder("sh", "-n", scriptFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue("sh -n timed out", process.waitFor(10, TimeUnit.SECONDS))
            assertEquals("sh -n failed: $output", 0, process.exitValue())
        } finally {
            scriptFile.delete()
        }

        assertTrue(AptSelfHealScript.SCRIPT.contains("Acquire::http::Pipeline-Depth=0"))
        assertTrue(AptSelfHealScript.SCRIPT.contains("Acquire::https::Pipeline-Depth=0"))
        assertTrue(AptSelfHealScript.SCRIPT.contains("dpkg --audit"))
        assertTrue(AptSelfHealScript.SCRIPT.contains("apt-get check"))
        assertTrue(AptSelfHealScript.SCRIPT.contains("--fix-broken --no-remove install -y"))
    }

    @Test
    fun `bundle options and repairer include non-pipelined retries and no-remove recovery`() {
        val opts = BuiltinPluginBundles.bundleAptOptions()
        assertTrue(opts.contains("Acquire::Retries=3"))
        assertTrue(opts.contains("Acquire::http::Pipeline-Depth=0"))
        assertTrue(opts.contains("Acquire::https::Pipeline-Depth=0"))

        val prep = BuiltinPluginBundles.bundlePreparationSteps().joinToString("\n")
        assertTrue(prep.contains("dpkg --audit"))
        assertTrue(prep.contains("apt-get check"))
        assertTrue(prep.contains("--fix-broken --no-remove install -y"))

        val installLine = ToolchainRepairer.aptInstallLine(opts, "curl")
        assertTrue(installLine.contains("--fix-broken --no-remove install -y"))
    }
}
