package top.wkbin.taixu.harness
/**
 * Single source of truth for Harness path semantics.
 */
class HarnessPathResolver() {
    fun resolveWorkingDirectory(explicitCwd: String?, workspace: String): String {
        val base = resolveWorkspaceBase(workspace)
        val candidate = explicitCwd?.takeIf { it.isNotBlank() } ?: return base
        val normalized = normalize(candidate)
        return if (normalized.startsWith("/")) canonicalizeAbsolute(normalized) else canonicalizeAbsolute("$base/$normalized")
    }

    fun resolveAbsolutePath(path: String, workspace: String): String {
        if (path.isBlank()) return resolveWorkingDirectory(null, workspace)
        val normalized = normalize(path)
        if (normalized.startsWith("/")) return canonicalizeAbsolute(normalized)
        return canonicalizeAbsolute(resolveWorkingDirectory(null, workspace) + "/" + normalized)
    }

    fun isWithinWorkspace(path: String, workspace: String): Boolean {
        if (workspace.isBlank() || path.isBlank()) return false
        if (path.indexOf(0.toChar()) >= 0 || workspace.indexOf(0.toChar()) >= 0) return false
        val resolved = resolveAbsolutePath(path, workspace)
        val resolvedWorkspace = resolveWorkingDirectory(null, workspace)
        if (resolvedWorkspace == "/") return false
        return resolved == resolvedWorkspace || resolved.startsWith("$resolvedWorkspace/")
    }

    private fun resolveWorkspaceBase(workspace: String): String {
        if (workspace.isBlank()) return DEFAULT_CWD
        val normalized = normalize(workspace)
        return if (normalized.startsWith("/")) canonicalizeAbsolute(normalized) else canonicalizeAbsolute("/workspace/$normalized")
    }

    private fun normalize(path: String): String = path.trim().replace('\\', '/')

    private fun canonicalizeAbsolute(rawPath: String): String {
        val stack = ArrayDeque<String>()
        for (segment in rawPath.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    companion object { const val DEFAULT_CWD = "/root" }
}
