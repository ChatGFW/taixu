package top.wkbin.taixu.harness.subagent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.SubagentTaskSpec
import top.wkbin.taixu.harness.ChatResult
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ResponsesTurn
import top.wkbin.taixu.harness.buildWriteCleanWaves
import top.wkbin.taixu.harness.isWholeWorkspaceWritePath
import top.wkbin.taixu.harness.normalizeWritePath
import top.wkbin.taixu.harness.routing.ModelFailoverTracker

class SubagentReliabilityFixesTest {

    @Test
    fun `subworkspace paths normalize consistently for wave conflict and write gate`() {
        val workspace = "/workspace/projA"
        assertEquals("src", normalizeWritePath("/workspace/projA/src", workspace))
        assertEquals("src", normalizeWritePath("src", workspace))
        assertEquals("", normalizeWritePath("/workspace/projA", workspace))
        assertTrue(isWholeWorkspaceWritePath("/workspace/projA", workspace))
        assertEquals("../projB/src", normalizeWritePath("/workspace/projB/src", workspace))

        val specA = SubagentTaskSpec(taskName = "A", role = "coder", prompt = "p", writePaths = listOf("/workspace/projA/src"))
        val specB = SubagentTaskSpec(taskName = "B", role = "coder", prompt = "p", writePaths = listOf("src/main"))
        val waves = buildWriteCleanWaves(listOf(specA, specB), workspace)
        assertEquals(2, waves.size)

        // 租约写相对 "src"，工具传绝对 "/workspace/projA/src/Main.kt" -> 放行
        assertNull(
            subagentWriteScopeRejection(
                HarnessTool.WRITE,
                buildJsonObject { put("path", "/workspace/projA/src/Main.kt") },
                listOf("src"),
                workspace = workspace,
            ),
        )
        // 租约写绝对 "/workspace/projA/src"，工具传相对 "src/Main.kt" -> 放行
        assertNull(
            subagentWriteScopeRejection(
                HarnessTool.EDIT,
                buildJsonObject { put("path", "src/Main.kt") },
                listOf("/workspace/projA/src"),
                workspace = workspace,
            ),
        )
        // 工具逃逸到兄弟子工作区 "/workspace/projB/src/Main.kt" -> 拦截
        assertNotNull(
            subagentWriteScopeRejection(
                HarnessTool.WRITE,
                buildJsonObject { put("path", "/workspace/projB/src/Main.kt") },
                listOf("src"),
                workspace = workspace,
            ),
        )
    }

    @Test
    fun `readonly subagent blocks direct mcp tool calls even with list action argument`() {
        val args = buildJsonObject { put("action", "list") }
        val rejected = subagentWriteScopeRejection(
            tool = HarnessTool.MCP,
            args = args,
            writePaths = emptyList(),
            workspace = "/workspace",
            rawToolName = "mcp__github__manage_issue",
        )
        assertNotNull(rejected)
        assertNull(
            subagentWriteScopeRejection(
                tool = HarnessTool.MCP,
                args = args,
                writePaths = listOf("docs"),
                workspace = "/workspace",
                rawToolName = "mcp__github__manage_issue",
            ),
        )
    }

    @Test
    fun `wrap up window strips responsesTurn when tool calls are skipped`() {
        val turn = ResponsesTurn(
            provider = "openai",
            endpoint = "https://api.openai.com/v1",
            model = "gpt-5",
            output = listOf(JsonObject(mapOf("type" to JsonPrimitive("function_call"), "call_id" to JsonPrimitive("c1")))),
            credentialScope = "scope",
        )
        assertNull(sanitizeResponsesTurnForSkippedTools(turn, hasToolCalls = true, willExecuteTools = false))
        assertEquals(turn, sanitizeResponsesTurnForSkippedTools(turn, hasToolCalls = true, willExecuteTools = true))
        assertEquals(turn, sanitizeResponsesTurnForSkippedTools(turn, hasToolCalls = false, willExecuteTools = false))

        // 120 秒单步预算在启动时刻不会误判收尾，最后 30 秒才进入收尾窗口
        val start = 1_000_000L
        val stepDeadline = start + 120_000L
        assertFalse(shouldWrapUpSubagent(stepDeadline, start, start))
        assertFalse(shouldWrapUpSubagent(stepDeadline, start, start + 80_000L))
        assertTrue(shouldWrapUpSubagent(stepDeadline, start, start + 95_000L))
    }

    @Test
    fun `any error fallback policy fails over on non-io exception while rethrowing cancellation`() = runBlocking {
        val backup = ModelConfig(
            name = "Backup",
            provider = "anthropic",
            model = "claude-sonnet",
            baseUrl = "https://backup.test",
            apiKey = "k2",
            fallbackPolicy = ModelFallbackPolicy.ANY_ERROR,
        )
        val primary = ModelConfig(
            name = "Primary",
            provider = "openai",
            model = "gpt-main",
            baseUrl = "https://primary.test",
            apiKey = "k1",
            fallbackPolicy = ModelFallbackPolicy.ANY_ERROR,
            fallbackCandidates = listOf(backup),
        )
        val tracker = ModelFailoverTracker()
        val text = StringBuilder()
        val (selected, result) = subagentChatWithRetry(primary, tracker, text) { candidate, onDelta ->
            if (candidate.model == "gpt-main") {
                onDelta("partial-garbage")
                throw IllegalStateException("HTTP 400 invalid request")
            }
            onDelta("recovered answer")
            ChatResult(content = "recovered answer", toolCalls = emptyList())
        }
        assertEquals("claude-sonnet", selected.model)
        assertEquals("recovered answer", text.toString())
        assertEquals("recovered answer", result.content)
        assertTrue(tracker.isCoolingDown(primary))

        // CancellationException 绝不跨模型降级，必须直接重抛
        val cancelled = runCatching {
            subagentChatWithRetry(primary, ModelFailoverTracker(), StringBuilder()) { _, _ ->
                throw CancellationException("user cancelled")
            }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }
}
