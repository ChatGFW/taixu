package top.wkbin.taixu.harness.checkpoint

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolExecutionRequest
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.WorkspaceFileAccess
import top.wkbin.taixu.harness.WorkspaceMutationSnapshots
import top.wkbin.taixu.harness.WorkspaceToolBackend
import top.wkbin.taixu.harness.WorkspaceToolRequest
import top.wkbin.taixu.harness.core.ToolGateDecision
import top.wkbin.taixu.harness.events.HarnessEventBus
import top.wkbin.taixu.runtime.shell.CommandResult

class WorkspaceGuardrailsAndSelectorsTest {

    @Test
    fun `read selector extracts git conflicts with hashline anchors and multi-ranges`() = runBlocking {
        val dir = Files.createTempDirectory("taixu-selector-test").toFile()
        try {
            val file = File(dir, "Conflict.kt")
            file.writeText(
                """
                package demo
                val keepTop = 1
                <<<<<<< HEAD
                val choice = "ours"
                =======
                val choice = "theirs"
                >>>>>>> branch
                val keepBottom = 2
                """.trimIndent() + "\n",
            )
            val access = WorkspaceFileAccess(dir)
            val backend = WorkspaceToolBackend(
                operationsFor = { access },
                snapshots = WorkspaceMutationSnapshots(store = null, events = HarnessEventBus()),
            )
            val conflictOut = backend.execute(
                WorkspaceToolRequest(
                    tool = HarnessTool.READ,
                    args = buildJsonObject {
                        put("path", JsonPrimitive("Conflict.kt"))
                        put("selector", JsonPrimitive("conflicts"))
                    },
                    sessionId = "s1",
                    workspace = dir.absolutePath,
                ),
            )
            assertTrue(conflictOut.success)
            assertTrue(conflictOut.output.contains("定位到 1 处 Git 合并冲突"))
            assertTrue(conflictOut.output.contains("<<<<<<< HEAD"))
            assertTrue(conflictOut.output.contains("|val choice = \"ours\""))

            val rangeOut = backend.execute(
                WorkspaceToolRequest(
                    tool = HarnessTool.READ,
                    args = buildJsonObject {
                        put("path", JsonPrimitive("Conflict.kt:1-2,8"))
                    },
                    sessionId = "s1",
                    workspace = dir.absolutePath,
                ),
            )
            assertTrue(rangeOut.success)
            assertTrue(rangeOut.output.contains("1:"))
            assertTrue(rangeOut.output.contains("第 3-7 行已省略"))
            assertTrue(rangeOut.output.contains("8:"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `guardrail checkpoints surface subdirectory AGENTS once per session and catch malformed json or line overflow`() = runBlocking {
        val dir = Files.createTempDirectory("taixu-guardrails-test").toFile()
        try {
            File(dir, "AGENTS.md").writeText("Root rule should not duplicate")
            val sub = File(dir, "feature/auth").apply { mkdirs() }
            File(sub, "AGENTS.md").writeText("Auth rule: never log raw tokens.")
            File(sub, "Login.kt").writeText("class Login\n")
            File(dir, "architecture-policy.json").writeText("""{"global":{"maxFileLines":400}}""")

            val access = WorkspaceFileAccess(dir)
            val plugin = workspaceGuardrailsPlugin(operationsFor = { access })
            val checkpoints = plugin.checkpoints

            val readReq = ToolExecutionRequest(
                call = ToolCall("c1", 1, HarnessTool.READ, buildJsonObject { put("path", JsonPrimitive("feature/auth/Login.kt")) }),
                sessionId = "sess-1",
                workspace = dir.absolutePath,
                operationId = "op-1",
            )
            val firstNote = checkpoints[0].after(readReq, ToolResult("r1", 2, "c1", true, "ok"))
            assertNotNull(firstNote)
            assertTrue(firstNote!!.contains("feature/auth/AGENTS.md"))
            assertTrue(firstNote.contains("Auth rule: never log raw tokens."))
            assertFalse(firstNote.contains("Root rule"))

            // Second read in same session does not re-inject the same subdirectory rule
            assertNull(checkpoints[0].after(readReq, ToolResult("r2", 3, "c1", true, "ok")))

            // Malformed JSON warning on write
            File(dir, "broken.json").writeText("{bad json")
            val jsonWriteReq = ToolExecutionRequest(
                call = ToolCall("c2", 4, HarnessTool.WRITE, buildJsonObject { put("path", JsonPrimitive("broken.json")) }),
                sessionId = "sess-1",
                workspace = dir.absolutePath,
                operationId = "op-1",
            )
            val lintNote = checkpoints[1].after(jsonWriteReq, ToolResult("r3", 5, "c2", true, "written"))
            assertNotNull(lintNote)
            assertTrue(lintNote!!.contains("JSON 语法校验未通过"))

            // Oversized source file warning (> 400 lines)
            File(sub, "Giant.kt").writeText((1..405).joinToString("\n") { "val x$it = $it" })
            val giantWriteReq = ToolExecutionRequest(
                call = ToolCall("c3", 6, HarnessTool.EDIT, buildJsonObject { put("path", JsonPrimitive("feature/auth/Giant.kt")) }),
                sessionId = "sess-1",
                workspace = dir.absolutePath,
                operationId = "op-1",
            )
            val sizeNote = checkpoints[1].after(giantWriteReq, ToolResult("r4", 7, "c3", true, "edited"))
            assertNotNull(sizeNote)
            assertTrue(sizeNote!!.contains("maxFileLines=400"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `workspace hook checkpoint fails closed on untrusted workspace and enforces exit code 2 block when trusted`() = runBlocking {
        val dir = Files.createTempDirectory("taixu-hooks-test").toFile()
        try {
            File(dir, ".taixu").mkdirs()
            File(dir, ".taixu/hooks.json").writeText(
                """{"preToolUse":[{"command":"check-write.sh","tools":["write"]}],"postToolUse":[{"command":"after-write.sh","tools":["write"]}]}""",
            )
            val access = WorkspaceFileAccess(dir)
            val req = ToolExecutionRequest(
                call = ToolCall("c1", 1, HarnessTool.WRITE, buildJsonObject { put("path", JsonPrimitive("a.txt")) }),
                sessionId = "s1",
                workspace = dir.absolutePath,
                operationId = "op1",
            )

            // Untrusted default: never executes hook command
            var invoked = false
            val untrusted = WorkspaceHookCheckpoint(
                filesFor = { access },
                commandRunner = { _, _ -> invoked = true; CommandResult(2, "", "blocked", 1) },
            )
            assertEquals(ToolGateDecision.Allow, untrusted.before(req))
            assertFalse(invoked)

            // Trusted workspace: exit code 2 blocks PreToolUse with feedback; exit code 0 annotates PostToolUse
            val trusted = WorkspaceHookCheckpoint(
                filesFor = { access },
                commandRunner = { _, cmd ->
                    if (cmd.commandLine == "check-write.sh") {
                        CommandResult(2, """{"reason":"Protected directory"}""", "", 5)
                    } else {
                        CommandResult(0, "formatted ok", "", 5)
                    }
                },
                trustPolicy = { true },
            )
            val gate = trusted.before(req)
            assertTrue(gate is ToolGateDecision.Block)
            assertEquals("Protected directory", (gate as ToolGateDecision.Block).reason)

            val postNote = trusted.after(req, ToolResult("r1", 2, "c1", true, "done"))
            assertEquals("[PostToolUse] formatted ok", postNote)
        } finally {
            dir.deleteRecursively()
        }
    }
}
