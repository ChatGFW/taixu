package top.wkbin.taixu.harness.checkpoint

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.harness.HarnessApiMapper
import top.wkbin.taixu.harness.ToolExecutionRequest
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.WorkspaceToolOperations
import top.wkbin.taixu.harness.core.ToolCheckpoint
import top.wkbin.taixu.harness.core.ToolGateDecision
import top.wkbin.taixu.runtime.shell.CommandResult
import top.wkbin.taixu.runtime.shell.ShellCommand

@Serializable
data class WorkspaceHooksManifest(
    val preToolUse: List<WorkspaceHookRule> = emptyList(),
    val postToolUse: List<WorkspaceHookRule> = emptyList(),
    val postToolUseFailure: List<WorkspaceHookRule> = emptyList(),
)

@Serializable
data class WorkspaceHookRule(
    val command: String,
    val tools: List<String> = emptyList(),
    val timeoutSeconds: Int = DEFAULT_HOOK_TIMEOUT_SECONDS,
) {
    fun matches(toolName: String): Boolean {
        if (tools.isEmpty() || "*" in tools) return true
        return tools.any { it.equals(toolName, ignoreCase = true) }
    }

    companion object {
        const val DEFAULT_HOOK_TIMEOUT_SECONDS = 8
        const val MAX_HOOK_TIMEOUT_SECONDS = 30
    }
}

fun interface WorkspaceHookTrustPolicy {
    suspend fun isWorkspaceTrustedForHooks(workspace: String): Boolean
}

/**
 * Opt-in declarative `.taixu/hooks.json` runner modeled after claw-code's `HookRunner` (`hooks.rs`),
 * adapted to TaiXu's `ToolCheckpoint` boundary:
 *
 * Security invariants:
 * - Default fail-closed: NEVER executes `.taixu/hooks.json` unless [trustPolicy] explicitly trusts [ToolExecutionRequest.workspace].
 * - Never mutates or replaces tool arguments (preserves `ApprovalPolicyEngine` SHA-256 argument hash binding).
 * - Exit code `0` = allow (optional JSON/text note); exit code `2` on `PreToolUse` = `ToolGateDecision.Block` with feedback to the model.
 * - All returned notes pass through `ToolExecutionBoundary`'s `SecretRedactor` and `MAX_NOTE_CHARS` cap.
 */
class WorkspaceHookCheckpoint(
    private val filesFor: (ToolExecutionRequest) -> WorkspaceToolOperations,
    private val commandRunner: suspend (request: ToolExecutionRequest, command: ShellCommand) -> CommandResult,
    private val trustPolicy: WorkspaceHookTrustPolicy = WorkspaceHookTrustPolicy { false },
) : ToolCheckpoint<ToolExecutionRequest, ToolResult> {

    override val id: String = "workspace-hooks"
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun before(request: ToolExecutionRequest): ToolGateDecision {
        val manifest = loadTrustedManifest(request) ?: return ToolGateDecision.Allow
        val toolName = request.call.rawToolName ?: HarnessApiMapper.apiName(request.call.tool)
        val matching = manifest.preToolUse.filter { it.command.isNotBlank() && it.matches(toolName) }.take(MAX_HOOKS_PER_STAGE)
        if (matching.isEmpty()) return ToolGateDecision.Allow

        for (rule in matching) {
            currentCoroutineContext().ensureActive()
            val outcome = runHookRule("PreToolUse", rule, request, toolName, toolOutput = null, isError = false)
            if (outcome.blocked) {
                return ToolGateDecision.Block(
                    outcome.message.ifBlank { "PreToolUse Hook 拦截了工具 `$toolName`。" },
                )
            }
        }
        return ToolGateDecision.Allow
    }

    override suspend fun after(request: ToolExecutionRequest, result: ToolResult): String? {
        if (result.awaitingApproval || result.approvalDeferred) return null
        val manifest = loadTrustedManifest(request) ?: return null
        val toolName = request.call.rawToolName ?: HarnessApiMapper.apiName(request.call.tool)
        val stageName = if (result.success) "PostToolUse" else "PostToolUseFailure"
        val rules = (if (result.success) manifest.postToolUse else manifest.postToolUseFailure)
            .filter { it.command.isNotBlank() && it.matches(toolName) }
            .take(MAX_HOOKS_PER_STAGE)
        if (rules.isEmpty()) return null

        val notes = ArrayList<String>()
        for (rule in rules) {
            currentCoroutineContext().ensureActive()
            val outcome = runHookRule(stageName, rule, request, toolName, result.output.take(MAX_ENV_OUTPUT_CHARS), !result.success)
            if (outcome.message.isNotBlank()) {
                notes += "[$stageName] ${outcome.message}"
            }
        }
        return notes.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private suspend fun loadTrustedManifest(request: ToolExecutionRequest): WorkspaceHooksManifest? {
        if (request.workspace.isBlank() || !trustPolicy.isWorkspaceTrustedForHooks(request.workspace)) return null
        val files = filesFor(request)
        if (files.existsOrNull(HOOKS_CONFIG_PATH) != true) return null
        val raw = (files.readTextForEdit(HOOKS_CONFIG_PATH) as? AppResult.Success)?.data ?: return null
        if (raw.length > MAX_MANIFEST_CHARS) return null
        return runCatching { json.decodeFromString(WorkspaceHooksManifest.serializer(), raw) }.getOrNull()
    }

    private data class HookOutcome(val blocked: Boolean, val message: String)

    private suspend fun runHookRule(
        event: String,
        rule: WorkspaceHookRule,
        request: ToolExecutionRequest,
        toolName: String,
        toolOutput: String?,
        isError: Boolean,
    ): HookOutcome {
        val timeoutSec = rule.timeoutSeconds.coerceIn(1, WorkspaceHookRule.MAX_HOOK_TIMEOUT_SECONDS)
        val env = buildMap {
            put("HOOK_EVENT", event)
            put("HOOK_TOOL_NAME", toolName)
            put("HOOK_TOOL_INPUT", request.call.args.toString().take(MAX_ENV_OUTPUT_CHARS))
            put("HOOK_TOOL_IS_ERROR", if (isError) "1" else "0")
            if (toolOutput != null) put("HOOK_TOOL_OUTPUT", toolOutput)
        }
        val shellCmd = ShellCommand(
            commandLine = rule.command,
            workingDirectory = request.workspace,
            environment = env,
            timeoutMs = timeoutSec * 1_000L,
            sessionId = request.sessionId,
        )
        val result = try {
            withTimeoutOrNull((timeoutSec * 1_000L + 500L).milliseconds) {
                commandRunner(request, shellCmd)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            return HookOutcome(blocked = false, message = "Hook 执行异常（已跳过）")
        } ?: return HookOutcome(blocked = false, message = "Hook 超时（>${timeoutSec}s）")

        val stdout = result.stdout.trim()
        val stderr = result.stderr.trim()
        val parsed = parseHookJsonOrPlain(stdout, stderr)
        return when (result.exitCode) {
            0 -> HookOutcome(blocked = parsed.first, message = parsed.second)
            2 -> HookOutcome(blocked = true, message = parsed.second.ifBlank { stderr.ifBlank { stdout } })
            else -> HookOutcome(blocked = false, message = parsed.second.ifBlank { stderr }.take(600))
        }
    }

    private fun parseHookJsonOrPlain(stdout: String, stderr: String): Pair<Boolean, String> {
        if (stdout.startsWith("{")) {
            val obj = runCatching { json.parseToJsonElement(stdout) as? JsonObject }.getOrNull()
            if (obj != null) {
                val deny = obj["deny"]?.jsonPrimitive?.contentOrNull?.equals("true", ignoreCase = true) == true ||
                    obj["decision"]?.jsonPrimitive?.contentOrNull?.equals("block", ignoreCase = true) == true
                val msg = obj["reason"]?.jsonPrimitive?.contentOrNull
                    ?: obj["message"]?.jsonPrimitive?.contentOrNull
                    ?: stderr
                return deny to msg.orEmpty().trim()
            }
        }
        val combined = listOf(stdout, stderr).filter { it.isNotEmpty() }.joinToString(" | ")
        return false to combined.take(800)
    }

    companion object {
        const val HOOKS_CONFIG_PATH = ".taixu/hooks.json"
        private const val MAX_MANIFEST_CHARS = 32_768
        private const val MAX_ENV_OUTPUT_CHARS = 4_096
        private const val MAX_HOOKS_PER_STAGE = 4

        /** Formats stdin/log payload structure for tests and external documentation. */
        fun buildPayloadJson(event: String, toolName: String, args: JsonObject, isError: Boolean): JsonObject =
            buildJsonObject {
                put("hook_event_name", event)
                put("tool_name", toolName)
                put("tool_input", args)
                put("is_error", isError)
            }
    }
}
