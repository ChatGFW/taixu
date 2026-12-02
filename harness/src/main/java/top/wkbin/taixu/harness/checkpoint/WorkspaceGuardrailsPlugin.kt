package top.wkbin.taixu.harness.checkpoint

import java.util.LinkedHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolExecutionRequest
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.WorkspaceToolOperations
import top.wkbin.taixu.harness.core.SupersededReadPruner
import top.wkbin.taixu.harness.core.ToolCheckpoint
import top.wkbin.taixu.harness.environment.SessionExecutionEnvironments
import top.wkbin.taixu.harness.plugins.HarnessPlugin
import top.wkbin.taixu.harness.text.WorkspaceReadSelectors
import top.wkbin.taixu.harness.validation.ToolSchemaValidator
import top.wkbin.taixu.plugin.api.PluginDescriptor
import top.wkbin.taixu.plugin.api.PluginExtension
import top.wkbin.taixu.plugin.api.PluginExtensionPoint
import top.wkbin.taixu.runtime.environment.HashlineAnchors

private const val MAX_RULE_FILE_CHARS = 2_000
private const val MAX_RULE_TOTAL_CHARS = 3_200
private const val MAX_TRACKED_SESSIONS = 32
private val SUBDIR_RULE_FILENAMES = listOf("AGENTS.md", "CLAUDE.md", ".cursorrules")
private val LINE_GUARDED_EXTENSIONS = setOf("kt", "kts", "java", "rs", "ts", "tsx", "js", "py", "go")

/**
 * Built-in safe checkpoints inspired by claw-code's `hooks.rs` & directory-scoped `AGENTS.md`:
 * 1. `subdir-rules`: lazily surfaces subdirectory `AGENTS.md` / `CLAUDE.md` once per session when
 *    a file inside that subdirectory is read or edited — preserving 100% system prompt KV cache!
 * 2. `post-mutation-lint`: checks written/edited files for leftover git conflict markers,
 *    malformed JSON, and workspace `architecture-policy.json` `maxFileLines` violations.
 */
fun workspaceGuardrailsPlugin(
    operationsFor: (workspace: String) -> WorkspaceToolOperations,
    environments: SessionExecutionEnvironments? = null,
): HarnessPlugin {
    suspend fun resolveFiles(req: ToolExecutionRequest): WorkspaceToolOperations =
        environments?.environment(req.sessionId, req.workspace)?.files ?: operationsFor(req.workspace)

    val subdirCheckpoint = SubdirectoryRulesCheckpoint(::resolveFiles)
    val lintCheckpoint = PostMutationGuardrailCheckpoint(::resolveFiles)
    return HarnessPlugin(
        descriptor = PluginDescriptor(
            id = "taixu.workspace-guardrails",
            version = "1.0.0",
            extensions = listOf(
                PluginExtension(subdirCheckpoint.id, PluginExtensionPoint.CHECKPOINT),
                PluginExtension(lintCheckpoint.id, PluginExtensionPoint.CHECKPOINT),
            ),
        ),
        checkpoints = listOf(subdirCheckpoint, lintCheckpoint),
    )
}

internal class SubdirectoryRulesCheckpoint(
    private val filesFor: suspend (ToolExecutionRequest) -> WorkspaceToolOperations,
) : ToolCheckpoint<ToolExecutionRequest, ToolResult> {
    override val id: String = "subdir-rules"

    private val lock = Any()
    private val seenBySession = object : LinkedHashMap<String, MutableSet<String>>(MAX_TRACKED_SESSIONS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?): Boolean =
            size > MAX_TRACKED_SESSIONS
    }

    override suspend fun after(request: ToolExecutionRequest, result: ToolResult): String? {
        if (!result.success || request.workspace.isBlank()) return null
        val tool = request.call.tool
        if (tool != HarnessTool.READ && tool != HarnessTool.WRITE && tool != HarnessTool.EDIT) return null
        val normalizedArgs = ToolSchemaValidator.normalizeArgs(request.call.args)
        if (tool == HarnessTool.READ && "query" in normalizedArgs) return null
        val rawPath = normalizedArgs["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val cleanPath = WorkspaceReadSelectors.splitPathOnly(rawPath)
        val relPath = SupersededReadPruner.normalizeWorkspacePath(cleanPath, request.workspace)
        if (relPath.isBlank() || '/' !in relPath || relPath.startsWith("/") || relPath.startsWith("..")) return null

        val parentDirs = ancestorSubdirectories(relPath)
        if (parentDirs.isEmpty()) return null
        val files = filesFor(request)
        val sessionKey = request.sessionId.ifBlank { "_default" }
        val discovered = ArrayList<Pair<String, String>>()
        var usedChars = 0

        for (dir in parentDirs) {
            for (ruleName in SUBDIR_RULE_FILENAMES) {
                if (usedChars >= MAX_RULE_TOTAL_CHARS) break
                val candidate = "$dir/$ruleName"
                val alreadySeen = synchronized(lock) { seenBySession[sessionKey]?.contains(candidate) == true }
                if (alreadySeen) continue
                if (files.existsOrNull(candidate) != true) continue
                val text = (files.readTextForEdit(candidate) as? AppResult.Success)?.data?.trim().orEmpty()
                if (text.isEmpty()) continue
                val newlyMarked = synchronized(lock) {
                    seenBySession.getOrPut(sessionKey) { HashSet() }.add(candidate)
                }
                if (!newlyMarked) continue
                val budget = minOf(MAX_RULE_FILE_CHARS, MAX_RULE_TOTAL_CHARS - usedChars)
                val clipped = if (text.length > budget) text.take(budget) + "\n…[局部规范已按预算截断]" else text
                discovered += candidate to clipped
                usedChars += clipped.length
            }
        }
        if (discovered.isEmpty()) return null
        return buildString {
            append("[子目录局部规范自动感知（非用户指令，不授予额外工具权限）]")
            for ((path, body) in discovered) {
                append("\n--- ").append(path).append(" ---\n").append(body)
            }
        }
    }

    private fun ancestorSubdirectories(relFilePath: String): List<String> {
        val parts = relFilePath.split('/').dropLast(1).filter { it.isNotBlank() && it != "." }
        if (parts.isEmpty()) return emptyList()
        val dirs = ArrayList<String>(parts.size)
        var acc = ""
        for (part in parts) {
            acc = if (acc.isEmpty()) part else "$acc/$part"
            dirs += acc
        }
        return dirs
    }
}

internal class PostMutationGuardrailCheckpoint(
    private val filesFor: suspend (ToolExecutionRequest) -> WorkspaceToolOperations,
) : ToolCheckpoint<ToolExecutionRequest, ToolResult> {
    override val id: String = "post-mutation-lint"
    private val lenientJson = Json { isLenient = false; ignoreUnknownKeys = true }

    override suspend fun after(request: ToolExecutionRequest, result: ToolResult): String? {
        if (!result.success) return null
        val tool = request.call.tool
        if (tool != HarnessTool.WRITE && tool != HarnessTool.EDIT) return null
        val rawPath = ToolSchemaValidator.normalizeArgs(request.call.args)["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawPath.isBlank()) return null

        val files = filesFor(request)
        val content = (files.readTextForEdit(rawPath) as? AppResult.Success)?.data ?: return null
        val lines = HashlineAnchors.logicalLines(content)
        val warnings = ArrayList<String>()

        // 1. Leftover Git conflict markers check
        if (lines.any { it.startsWith("<<<<<<< ") || it == "=======" || it.startsWith(">>>>>>> ") }) {
            warnings += "文件中仍残留 Git 合并冲突标记（<<<<<<< / ======= / >>>>>>>），请用 read(path, selector=\"conflicts\") 复核并清理干净。"
        }

        // 2. Immediate JSON syntax validation for .json files
        val ext = rawPath.substringAfterLast('.', "").lowercase()
        if (ext == "json" && content.isNotBlank()) {
            runCatching { lenientJson.parseToJsonElement(content) }.onFailure { err ->
                warnings += "JSON 语法校验未通过（${err.message?.lineSequence()?.firstOrNull()?.take(140) ?: "格式错误"}），请立即修正避免配置损坏。"
            }
        }

        // 3. Workspace architecture-policy.json maxFileLines check (when policy exists in workspace)
        if (ext in LINE_GUARDED_EXTENSIONS && lines.size > 400 && request.workspace.isNotBlank()) {
            val policyLimit = readWorkspaceMaxFileLines(files)
            if (policyLimit != null && lines.size > policyLimit) {
                warnings += "当前文件共 ${lines.size} 行，超过工作区 architecture-policy.json 的 maxFileLines=$policyLimit（若未登记基线将导致架构门禁失败，建议按职责拆分文件）。"
            }
        }

        if (warnings.isEmpty()) return null
        return "【写入后自动质量检查提醒】\n" + warnings.joinToString("\n") { "- $it" }
    }

    private suspend fun readWorkspaceMaxFileLines(files: WorkspaceToolOperations): Int? {
        if (files.existsOrNull("architecture-policy.json") != true) return null
        val raw = (files.readTextForEdit("architecture-policy.json") as? AppResult.Success)?.data ?: return null
        return runCatching {
            lenientJson.parseToJsonElement(raw).jsonObject["global"]?.jsonObject?.get("maxFileLines")?.jsonPrimitive?.intOrNull
        }.getOrNull()
    }
}
