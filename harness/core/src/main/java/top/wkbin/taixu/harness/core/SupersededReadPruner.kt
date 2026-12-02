package top.wkbin.taixu.harness.core

enum class FileStepKind {
    READ,
    WRITE,
    EDIT,
}

data class FileOperationStep(
    val messageIndex: Int,
    val callId: String,
    val resultId: String,
    val kind: FileStepKind,
    val normalizedPath: String,
    val succeeded: Boolean,
)

/**
 * Trident Stage-1 Supersede (pure deterministic pre-compaction pruning):
 * identifies earlier successful file READ results whose target path was later
 * successfully mutated by WRITE or EDIT, while preserving tool_call/tool_result pairing.
 */
object SupersededReadPruner {

    /**
     * Returns a map of `supersededReadResultId -> latestSupersedingMutationCallId`.
     *
     * Invariants:
     * - Only `succeeded == true` WRITE/EDIT steps can supersede earlier READs.
     * - Results in [protectedResultIds] are never pruned (preserves active KV prefix or tail).
     * - Blank paths are ignored so ambiguous calls never cross-contaminate unrelated files.
     */
    fun findSupersededReads(
        steps: List<FileOperationStep>,
        protectedResultIds: Set<String> = emptySet(),
    ): Map<String, String> {
        if (steps.size < 2) return emptyMap()
        val latestMutationByPath = HashMap<String, FileOperationStep>()
        for (step in steps) {
            if (!step.succeeded || step.normalizedPath.isBlank()) continue
            if (step.kind == FileStepKind.WRITE || step.kind == FileStepKind.EDIT) {
                val prev = latestMutationByPath[step.normalizedPath]
                if (prev == null || step.messageIndex >= prev.messageIndex) {
                    latestMutationByPath[step.normalizedPath] = step
                }
            }
        }
        if (latestMutationByPath.isEmpty()) return emptyMap()

        val superseded = LinkedHashMap<String, String>()
        for (step in steps) {
            if (step.kind != FileStepKind.READ || !step.succeeded) continue
            if (step.resultId in protectedResultIds) continue
            val mutation = latestMutationByPath[step.normalizedPath] ?: continue
            if (step.messageIndex < mutation.messageIndex) {
                superseded[step.resultId] = mutation.callId
            }
        }
        return superseded
    }

    /** Canonicalizes workspace-relative and `/workspace/...` paths without filesystem I/O. */
    fun normalizeWorkspacePath(rawPath: String, workspaceRoot: String = ""): String {
        val trimmed = rawPath.trim().replace('\\', '/')
        if (trimmed.isEmpty()) return ""
        val ws = workspaceRoot.trim().replace('\\', '/').trimEnd('/')
        val relative = when {
            ws.isNotEmpty() && trimmed.startsWith("$ws/") -> trimmed.removePrefix("$ws/")
            trimmed.startsWith("/workspace/") -> trimmed.removePrefix("/workspace/")
            else -> trimmed
        }
        val segments = ArrayDeque<String>()
        for (part in relative.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty() && segments.last() != "..") segments.removeLast() else segments.addLast(part)
                else -> segments.addLast(part)
            }
        }
        val joined = segments.joinToString("/")
        return if (relative.startsWith("/") && ws.isEmpty() && !trimmed.startsWith("/workspace/")) "/$joined" else joined
    }
}
