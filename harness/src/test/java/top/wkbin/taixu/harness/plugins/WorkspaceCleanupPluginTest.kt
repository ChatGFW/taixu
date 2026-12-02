package top.wkbin.taixu.harness.plugins

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.InMemoryWorkspaceFileRegistry
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupEngine

class WorkspaceCleanupPluginTest {
    private val root = Files.createTempDirectory("cleanup-plugin").toFile()
    private val registry = InMemoryWorkspaceFileRegistry()
    private val plugin = workspaceCleanupPlugin(WorkspaceCleanupEngine(registry, workspaceRootFor = { root }))

    private suspend fun call(id: String, args: Map<String, String> = emptyMap(), session: String = "s-new"): PluginToolOutput {
        val tool = plugin.tools.single { it.id == id }
        val json: JsonObject = buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }
        return tool.execute(PluginToolRequest(json, session, "proj", null))
    }

    @Test
    fun inventoryPlanApplyRestoreAndPurgeFlow() = runBlocking {
        java.io.File(root, ".taixu-tmp").mkdirs()
        java.io.File(root, ".taixu-tmp/probe.log").writeText("x".repeat(64))
        java.io.File(root, "README.user").writeText("keep me")

        val before = call("inventory")
        assertTrue(before.text.contains("未登记"))
        assertTrue(before.text.contains("最近清理：无"))

        val plan = call("plan")
        assertTrue(plan.success)
        val planId = Regex("plan_id：([a-zA-Z0-9-]+)").find(plan.text)!!.groupValues[1]
        assertTrue(plan.text.contains(".taixu-tmp/probe.log"))
        assertFalse(plan.text.contains("README.user |"))

        val applied = call("apply", mapOf("plan_id" to planId))
        assertTrue(applied.text, applied.success)
        val batchId = Regex("回收站批次：([a-zA-Z0-9-]+)").find(applied.text)!!.groupValues[1]
        assertFalse(java.io.File(root, ".taixu-tmp/probe.log").exists())
        assertTrue(java.io.File(root, "README.user").exists())

        assertTrue(call("trash-list").text.contains(batchId))
        assertTrue(call("trash-restore", mapOf("batch_id" to batchId)).success)
        assertTrue(java.io.File(root, ".taixu-tmp/probe.log").exists())

        val laterSession = call("inventory", session = "another-session")
        assertTrue(laterSession.text.contains("移入回收站 1 个"))
        assertEquals(1, registry.logs.size)

        val replan = Regex("plan_id：([a-zA-Z0-9-]+)").find(call("plan").text)!!.groupValues[1]
        call("apply", mapOf("plan_id" to replan))
        assertTrue(call("trash-purge").text.contains("已永久删除 1 个批次"))
        assertTrue(call("trash-list").text.contains("回收站为空"))
    }

    @Test
    fun applyRejectsUnknownPlanAndProtectedPaths() = runBlocking {
        java.io.File(root, "user.bin").writeText("data")
        assertFalse(call("apply", mapOf("plan_id" to "nope")).success)
        val planId = Regex("plan_id：([a-zA-Z0-9-]+)").find(call("plan").text)!!.groupValues[1]
        val refused = call("apply", mapOf("plan_id" to planId, "paths" to "user.bin"))
        assertFalse(refused.success)
        assertTrue(java.io.File(root, "user.bin").exists())
    }
}
