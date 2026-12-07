package top.wkbin.taixu.ui.settings

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneDiagnosticsPackagerTest {
    @Test
    fun `packages runtime log and recent phone trajectories into zip archive`() {
        val root = Files.createTempDirectory("phone-diag-test").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }

            val emptyResult = PhoneDiagnosticsPackager.packageDiagnostics(filesDir, cacheDir)
            assertTrue(emptyResult.isFailure)

            File(filesDir, "linux-runtime/logs/runtime.log").apply {
                parentFile?.mkdirs()
                writeText("INFO boot ok\n")
            }
            File(filesDir, "phone-trajectories/default/17000001.jsonl").apply {
                parentFile?.mkdirs()
                writeText("{\"type\":\"start\"}\n")
            }

            val zipFile = PhoneDiagnosticsPackager.packageDiagnostics(filesDir, cacheDir).getOrThrow()
            assertTrue(zipFile.isFile)
            ZipFile(zipFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue("logs/runtime.log" in names)
                assertTrue("trajectories/default/17000001.jsonl" in names)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `trajectory reader parses start step and finish latencies`() {
        val root = Files.createTempDirectory("phone-traj-reader-test").toFile()
        try {
            val trace = File(root, "phone-trajectories/default/17000002.jsonl").apply {
                parentFile?.mkdirs()
                writeText(
                    """
                    {"type":"start","ts":17000002,"session":"default","goal":"打开设置","model":"glm-phone"}
                    {"type":"step","ts":17000100,"step":1,"thought":"点设置图标","actions":["Tap(500,500)"],"outcomes":["ok"],"ui_node_count":12,"state_ms":35,"llm_ms":420,"inject_ms":90}
                    {"type":"finish","ts":17000200,"success":true,"steps":1,"state_ms_total":35,"llm_ms_total":420,"inject_ms_total":90,"reason":"已完成"}
                    """.trimIndent() + "\n",
                )
            }
            val runs = PhoneTrajectoryReader.loadRecentRuns(root)
            assertEquals(1, runs.size)
            val run = runs.first()
            assertEquals("打开设置", run.goal)
            assertEquals(true, run.success)
            assertEquals(35L, run.totalStateMs)
            assertEquals(420L, run.totalLlmMs)
            assertEquals(90L, run.totalInjectMs)
            assertEquals(1, run.steps.size)
            assertEquals(12, run.steps.first().uiNodeCount)
            assertTrue(trace.isFile)
        } finally {
            root.deleteRecursively()
        }
    }
}
