package top.wkbin.taixu.harness.compaction

import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.harness.ContextWindowPolicy
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.core.FileOperationStep
import top.wkbin.taixu.harness.core.FileStepKind
import top.wkbin.taixu.harness.core.SupersededReadPruner
import top.wkbin.taixu.harness.validation.ToolSchemaValidator

/**
 * Non-destructive projection adapter for [SupersededReadPruner].
 *
 * Replaces only the `output` text of superseded `read` [ToolResult]s (keeping `ToolCall`/`ToolResult`
 * pairs and `ResponsesTurn` IDs intact, and preserving original Room entries for `history_read`).
 */
internal object HarnessSupersededReads {
    const val MIN_PRUNABLE_CHARS = 240
    private const val KEEP_CURRENT_TURN_TAIL_RESULTS = 2

    /**
     * Historical pass: protects all tool results in the active user turn (`index > lastUserIndex`)
     * plus the last [keepRecentResults] tool results, so active KV prefix cache is untouched.
     */
    fun pruneHistorical(
        messages: List<HarnessMessage>,
        workspacePath: String = "",
        keepRecentResults: Int = ContextWindowPolicy.KEEP_RECENT_TOOL_RESULTS,
    ): List<HarnessMessage> {
        if (messages.size < 4) return messages
        val lastUserIndex = messages.indexOfLast { it is UserMessage }
        val protectedIds = messages.filterIsInstance<ToolResult>()
            .takeLast(keepRecentResults.coerceAtLeast(0))
            .mapTo(mutableSetOf()) { it.id }
        messages.forEachIndexed { index, msg ->
            if (index > lastUserIndex && msg is ToolResult) protectedIds.add(msg.id)
        }
        return applyPruning(messages, workspacePath, protectedIds)
    }

    /**
     * Pre-compaction pass for long single-turn coding loops: runs ONLY when projected history
     * exceeds [foldingBudgetTokens], folding superseded reads inside the current turn before
     * falling back to head/tail truncation or an LLM summary round.
     */
    fun pruneCurrentTurnOverBudget(
        messages: List<HarnessMessage>,
        workspacePath: String = "",
        foldingBudgetTokens: Int,
    ): List<HarnessMessage> {
        if (messages.size < 4) return messages
        val currentTokens = messages.sumOf(ContextWindowPolicy::tokensOf)
        if (currentTokens <= foldingBudgetTokens) return messages
        val protectedIds = messages.filterIsInstance<ToolResult>()
            .takeLast(KEEP_CURRENT_TURN_TAIL_RESULTS)
            .mapTo(mutableSetOf()) { it.id }
        return applyPruning(messages, workspacePath, protectedIds)
    }

    private fun applyPruning(
        messages: List<HarnessMessage>,
        workspacePath: String,
        protectedResultIds: Set<String>,
    ): List<HarnessMessage> {
        val callsById = HashMap<String, ToolCall>()
        val rawPathByCallId = HashMap<String, String>()
        messages.forEach { msg ->
            if (msg is ToolCall && (msg.tool == HarnessTool.READ || msg.tool == HarnessTool.WRITE || msg.tool == HarnessTool.EDIT)) {
                val normalizedArgs = ToolSchemaValidator.normalizeArgs(msg.args)
                if (msg.tool == HarnessTool.READ && "query" in normalizedArgs) return@forEach
                val path = normalizedArgs["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (path.isNotBlank()) {
                    callsById[msg.id] = msg
                    rawPathByCallId[msg.id] = path
                }
            }
        }
        if (callsById.isEmpty()) return messages

        val steps = ArrayList<FileOperationStep>()
        messages.forEachIndexed { index, msg ->
            if (msg !is ToolResult || msg.awaitingApproval || msg.approvalDeferred) return@forEachIndexed
            val call = callsById[msg.toolCallId] ?: return@forEachIndexed
            if (call.tool == HarnessTool.READ && (msg.imageAttachments.isNotEmpty() || "image_payload" in msg.metadata)) {
                return@forEachIndexed
            }
            val rawPath = rawPathByCallId[call.id].orEmpty()
            val normalizedPath = SupersededReadPruner.normalizeWorkspacePath(rawPath, workspacePath)
            if (normalizedPath.isBlank()) return@forEachIndexed
            val kind = when (call.tool) {
                HarnessTool.READ -> FileStepKind.READ
                HarnessTool.WRITE -> FileStepKind.WRITE
                HarnessTool.EDIT -> FileStepKind.EDIT
                else -> return@forEachIndexed
            }
            steps += FileOperationStep(
                messageIndex = index,
                callId = call.id,
                resultId = msg.id,
                kind = kind,
                normalizedPath = normalizedPath,
                succeeded = msg.success,
            )
        }
        val superseded = SupersededReadPruner.findSupersededReads(steps, protectedResultIds)
        if (superseded.isEmpty()) return messages

        var changed = false
        val transformed = messages.map { msg ->
            if (msg !is ToolResult) return@map msg
            val mutationCallId = superseded[msg.id] ?: return@map msg
            if (msg.output.length <= MIN_PRUNABLE_CHARS) return@map msg
            val displayPath = rawPathByCallId[msg.toolCallId] ?: "目标文件"
            val replacement = "【历史读取已由后续修改覆盖】文件 $displayPath 后续已在工具调用 #$mutationCallId 中更新，" +
                "早期快照与旧 Hashline 行锚已折叠以避免过期行号干扰。如需当前内容请重新 read；" +
                "如需回看历史快照请调用 history_read(message_id=\"${msg.id}\")。"
            if (replacement.length >= msg.output.length) return@map msg
            changed = true
            msg.copy(output = replacement)
        }
        return if (changed) transformed else messages
    }
}
