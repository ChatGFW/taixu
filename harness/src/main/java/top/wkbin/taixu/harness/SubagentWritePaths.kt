package top.wkbin.taixu.harness

/**
 * 规范化写路径：统一分隔符、按段消解 `.` 与 `..`、去掉首尾斜杠，保证跨子任务的路径比较稳定。
 *
 * 必须按段消解 `..`：只做字符串裁剪时 `docs` 与 `docs/../src` 会被判为互不冲突而排进同一波，
 * 写租约的冲突检测形同虚设；同理租约校验里 `docs/../x` 会因前缀匹配被误放行。
 * 绝对路径 `/workspace/...` 与相对路径属于同一租约空间，只剥绝对形式的全局前缀，
 * 避免把项目内真实的 `workspace/` 子目录误当全局根。
 */
internal fun normalizeWritePath(path: String, workspace: String = ""): String {
    val cleaned = path.trim().replace('\\', '/')
    if (cleaned == "*") return "*"
    if (!cleaned.startsWith('/')) {
        val (escaped, relSegments) = resolveSegments(cleaned.split('/'))
        return "../".repeat(escaped) + relSegments.joinToString("/")
    }
    val (escaped, absSegments) = resolveSegments(cleaned.split('/'))
    val wsClean = workspace.trim().replace('\\', '/').trimEnd('/')
    if (escaped == 0 && wsClean.isNotEmpty()) {
        val wsPath = if (wsClean.startsWith('/')) wsClean else "/workspace/$wsClean"
        val (_, wsSegments) = resolveSegments(wsPath.split('/'))
        if (wsSegments.isNotEmpty()) {
            if (absSegments.size >= wsSegments.size && absSegments.subList(0, wsSegments.size) == wsSegments) {
                return absSegments.drop(wsSegments.size).joinToString("/")
            }
            if (wsSegments.first() == "workspace" && absSegments.firstOrNull() == "workspace") {
                val common = wsSegments.zip(absSegments).takeWhile { it.first == it.second }.size
                return "../".repeat(wsSegments.size - common) + absSegments.drop(common).joinToString("/")
            }
        }
    }
    val stripped = if (escaped == 0 && absSegments.firstOrNull() == "workspace") absSegments.drop(1) else absSegments
    return "../".repeat(escaped) + stripped.joinToString("/")
}

private fun resolveSegments(rawSegments: List<String>): Pair<Int, List<String>> {
    val segments = ArrayDeque<String>()
    var escaped = 0
    rawSegments.forEach { segment ->
        when {
            segment.isEmpty() || segment == "." -> Unit
            segment == ".." -> if (segments.isEmpty()) escaped++ else segments.removeLast()
            else -> segments.addLast(segment)
        }
    }
    return escaped to segments.toList()
}

/**
 * 是否为整工作区租约。`*` 与 `.` 都表示整个工作区；`.` 或工作区自身归一化后为空串，
 * 空串同样是"工作区根"，不能当成未声明。
 */
internal fun isWholeWorkspaceWritePath(path: String, workspace: String = ""): Boolean =
    normalizeWritePath(path, workspace) in WHOLE_WORKSPACE_SCOPES

internal val WHOLE_WORKSPACE_SCOPES = setOf("*", "")

internal fun writePathsConflict(left: String, right: String, workspace: String = ""): Boolean {
    val a = normalizeWritePath(left, workspace)
    val b = normalizeWritePath(right, workspace)
    if (a in WHOLE_WORKSPACE_SCOPES || b in WHOLE_WORKSPACE_SCOPES) return true
    return a == b || a.startsWith("$b/") || b.startsWith("$a/")
}
