package top.wkbin.taixu.harness.parity

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.database.AppDatabase
import top.wkbin.taixu.core.database.HarnessEntryEntity
import top.wkbin.taixu.core.database.HarnessLaneEntity
import top.wkbin.taixu.core.database.HarnessOperationEntity
import top.wkbin.taixu.core.database.RoomAgentContextRepository
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.security.SecretRedactor
import top.wkbin.taixu.harness.AgentContextExecutor
import top.wkbin.taixu.harness.ApprovalPolicyEngine
import top.wkbin.taixu.harness.ChatUsage
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.HarnessPathResolver
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolExecutionRequest
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.WorkspaceFileAccess
import top.wkbin.taixu.harness.WorkspaceMutationSnapshots
import top.wkbin.taixu.harness.WorkspaceToolBackend
import top.wkbin.taixu.harness.WorkspaceToolRequest
import top.wkbin.taixu.harness.checkpoint.workspaceGuardrailsPlugin
import top.wkbin.taixu.harness.compaction.HarnessSupersededReads
import top.wkbin.taixu.harness.diagnostics.PromptCacheBreakReason
import top.wkbin.taixu.harness.diagnostics.RequestDiagnosticsStore
import top.wkbin.taixu.harness.directory.CapabilityToolRouter
import top.wkbin.taixu.harness.events.HarnessEventBus
import top.wkbin.taixu.harness.task.DeliveryVerificationLevel
import top.wkbin.taixu.harness.task.DeliveryVerificationState
import top.wkbin.taixu.harness.task.TaskDeliveryBuilder
import top.wkbin.taixu.harness.withRecoveryAdvice

/**
 * Declarative offline Parity Scenario Matrix (inspired by claw-code's `mock_parity_scenarios.json`
 * + `mock_parity_harness`), verifying all P0–P2 Harness capabilities with zero API keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HarnessParityScenarioSuiteTest {

    private data class ParityScenario(
        val id: String,
        val lane: String,
        val verify: suspend () -> Unit,
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `executes complete claw-code parity scenario matrix offline`() = runBlocking {
        val scenarios = listOf(
            ParityScenario("p0_1_superseded_read_pruning", "context-compaction") {
                val staleBody = (1..50).joinToString("\n") { "$it:ab|val v$it = $it" }
                val history = listOf(
                    UserMessage("u1", 1, "update App.kt"),
                    ToolCall("r-call", 2, HarnessTool.READ, buildJsonObject { put("path", JsonPrimitive("App.kt")) }),
                    ToolResult("r-res", 3, "r-call", true, staleBody),
                    ToolCall("e-call", 4, HarnessTool.EDIT, buildJsonObject { put("path", JsonPrimitive("App.kt")) }),
                    ToolResult("e-res", 5, "e-call", true, "edited"),
                    UserMessage("u2", 6, "next step"),
                )
                val projected = HarnessSupersededReads.pruneHistorical(history, keepRecentResults = 1)
                assertTrue((projected[2] as ToolResult).output.contains("#e-call"))
            },
            ParityScenario("p0_2_prompt_cache_unexpected_drift_detection", "diagnostics") {
                val diagnostics = RequestDiagnosticsStore(SecretRedactor())
                diagnostics.record("s", "op", 1, 1, "anthropic", """{"model":"c","system":"s1","tools":[{"n":"read"}],"messages":[{"role":"user","content":"hi"}]}""", 100)
                diagnostics.recordCacheUsage("s", "op", 1, 1, ChatUsage(inputTokens = 4000, cacheReadTokens = 3500))
                diagnostics.record("s", "op", 2, 1, "anthropic", """{"model":"c","system":"s1","tools":[{"n":"read"},{"n":"mutated"}],"messages":[{"role":"user","content":"hi"},{"role":"user","content":"next"}]}""", 120)
                val event = diagnostics.recordCacheUsage("s", "op", 2, 1, ChatUsage(inputTokens = 4200, cacheReadTokens = 0))
                assertNotNull(event)
                assertTrue(event!!.unexpected)
                assertEquals(PromptCacheBreakReason.TOOLS_SCHEMA_DRIFT, event.reason)
            },
            ParityScenario("p0_3_green_contract_delivery_evidence", "verification") {
                val entries = listOf<HarnessMessage>(
                    ToolCall("w1", 1, HarnessTool.WRITE, buildJsonObject { put("path", JsonPrimitive("A.kt")) }),
                    ToolResult("wr1", 2, "w1", true, "ok"),
                    ToolCall("b1", 3, HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("./gradlew assembleDebug")) }),
                    ToolResult("br1", 4, "b1", true, "BUILD SUCCESSFUL"),
                ).mapIndexed { idx, m ->
                    HarnessEntryEntity(
                        idx.toLong() + 1,
                        m.id,
                        "s",
                        null,
                        m.createdAt,
                        "message",
                        payloadJson = json.encodeToString(HarnessMessage.serializer(), m),
                    )
                }
                val op = HarnessOperationEntity("op", "s", "main", "run", "running", "provider_settled", 1, 1, null, "{}")
                val delivery = TaskDeliveryBuilder(json).build("t", op, HarnessLaneEntity("s", "main", entries.last().id, "op", updatedAt = 4), entries, 5)
                assertEquals(DeliveryVerificationState.VERIFIED, delivery.report.verification.state)
                assertEquals(DeliveryVerificationLevel.WORKSPACE_BUILD, delivery.report.verification.level)
            },
            ParityScenario("p1_4_and_5_guardrails_and_conflict_selector", "file-tools") {
                val ws = Files.createTempDirectory("parity-ws").toFile()
                try {
                    File(ws, "sub").mkdirs()
                    File(ws, "sub/CLAUDE.md").writeText("Use Miuix components only.")
                    File(ws, "sub/Conflict.kt").writeText("<<<<<<< HEAD\nval a=1\n=======\nval a=2\n>>>>>>> dev\n")
                    val access = WorkspaceFileAccess(ws)
                    val backend = WorkspaceToolBackend({ access }, WorkspaceMutationSnapshots(null, HarnessEventBus()))
                    val readRes = backend.execute(
                        WorkspaceToolRequest(
                            HarnessTool.READ,
                            buildJsonObject {
                                put("path", JsonPrimitive("sub/Conflict.kt"))
                                put("selector", JsonPrimitive(":conflicts"))
                            },
                            sessionId = "s",
                            workspace = ws.absolutePath,
                        ),
                    )
                    assertTrue(readRes.success && readRes.output.contains("定位到 1 处 Git 合并冲突"))

                    val plugin = workspaceGuardrailsPlugin({ access })
                    val note = plugin.checkpoints.first { it.id == "subdir-rules" }.after(
                        ToolExecutionRequest(
                            ToolCall("c1", 1, HarnessTool.READ, buildJsonObject { put("path", JsonPrimitive("sub/Conflict.kt")) }),
                            "s",
                            ws.absolutePath,
                            "op",
                        ),
                        ToolResult("r1", 2, "c1", true, readRes.output),
                    )
                    assertTrue(note.orEmpty().contains("Use Miuix components only."))
                } finally {
                    ws.deleteRecursively()
                }
            },
            ParityScenario("p1_6_shell_env_wrapper_sed_and_hook_config_policy", "permissions") {
                val ws = Files.createTempDirectory("parity-policy").toFile()
                try {
                    val engine = ApprovalPolicyEngine(HarnessPathResolver())
                    // Safe env + wrapper + git read-only subcommand passes PLAN and ASSISTED
                    assertNull(engine.planBlock(HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("LANG=C timeout 15s git rev-parse HEAD")) }))
                    assertFalse(engine.decide(ApprovalMode.ASSISTED, HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("CI=1 ./gradlew testDebugUnitTest")) }, ws.absolutePath).required)
                    // Read-only sed -n passes PLAN, while sed -i and GNU sed /e or /w are blocked!
                    assertNull(engine.planBlock(HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("sed -n '1,20p' README.md")) }))
                    assertNotNull(engine.planBlock(HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("sed -i 's/a/b/' README.md")) }))
                    assertNotNull(engine.planBlock(HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("sed 's/a/b/e' README.md")) }))
                    assertNotNull(engine.planBlock(HarnessTool.BASE, buildJsonObject { put("command", JsonPrimitive("sed 's/a/b/w /tmp/pwn' README.md")) }))
                    // Writing .taixu/hooks.json escalates to critical even inside workspace in ASSISTED mode!
                    val hookWrite = engine.decide(
                        ApprovalMode.ASSISTED,
                        HarnessTool.WRITE,
                        buildJsonObject { put("path", JsonPrimitive(".taixu/hooks.json")) },
                        ws.absolutePath,
                    )
                    assertTrue(hookWrite.required)
                    assertEquals("critical", hookWrite.riskLevel)
                } finally {
                    ws.deleteRecursively()
                }
            },
            ParityScenario("p2_7_capability_search_and_mcp_recovery_advice", "capabilities") {
                val router = CapabilityToolRouter(mcpManager = null, hostExecutor = { _, _, _, _ -> true to "ok" })
                val (ok, listing) = router.execute(
                    buildJsonObject {
                        put("action", JsonPrimitive("list"))
                        put("query", JsonPrimitive("+freeze package"))
                    },
                    workspace = "",
                    parentToolCallId = "p1",
                    operationId = "op1",
                    sessionId = "s1",
                    metadata = mutableMapOf(),
                )
                assertTrue(ok)
                assertTrue(listing.contains("app_freeze"))

                val failedMcp = ToolResult("m1", 1, "mc1", false, "HTTP 401 Unauthorized: OAuth token expired")
                    .withRecoveryAdvice(HarnessTool.MCP)
                val recovery = failedMcp.recovery
                assertNotNull(recovery)
                assertFalse(recovery!!.recoverable)
                assertEquals("mcp_reauth_required", recovery.nextActions.single().kind)
            },
            ParityScenario("p2_8_memory_four_categories_and_antislop_hygiene", "memory") {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
                try {
                    val executor = AgentContextExecutor(RoomAgentContextRepository(db.agentContextDao()), json)
                    val (savedOk, savedMsg) = executor.executeMemory(
                        buildJsonObject {
                            put("action", JsonPrimitive("save"))
                            put("kind", JsonPrimitive("feedback"))
                            put("key", JsonPrimitive("coding.max_lines"))
                            put("value", JsonPrimitive("[用户] 单文件严格保持 <= 400 行"))
                        },
                        sessionId = "s1",
                        workspace = "/workspace/demo",
                    )
                    assertTrue(savedOk)
                    assertTrue(savedMsg.contains("feedback"))

                    val codeSlop = "```kotlin\n" + (1..30).joinToString("\n") { "fun f$it() = $it" } + "\n```"
                    val (slopOk, slopMsg) = executor.executeMemory(
                        buildJsonObject {
                            put("action", JsonPrimitive("save"))
                            put("kind", JsonPrimitive("project"))
                            put("key", JsonPrimitive("dump.code"))
                            put("value", JsonPrimitive(codeSlop))
                        },
                        sessionId = "s1",
                        workspace = "/workspace/demo",
                    )
                    assertFalse(slopOk)
                    assertTrue(slopMsg.contains("scratchpad"))
                } finally {
                    db.close()
                }
            },
        )

        val executedIds = mutableListOf<String>()
        for (scenario in scenarios) {
            scenario.verify()
            executedIds += "${scenario.lane}:${scenario.id}"
        }
        assertEquals(7, executedIds.size)
    }
}
