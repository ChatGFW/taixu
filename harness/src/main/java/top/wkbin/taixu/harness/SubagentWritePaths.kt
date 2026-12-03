package top.wkbin.taixu.harness

/**
 * 规范化写路径：统一分隔符、按段消解 `.` 与 `..`、去掉首尾斜杠，保证跨子任务的路径比较稳定。
 *
 * 必须按段消解 `..`：只做字符串裁剪时 `docs` 与 `docs/../src` 会被判为互不冲突而排进同一波，
 * 写租约的冲突检测形同虚设；同理租约校验里 `docs/../x` 会因前缀匹配被误放行。
 * 绝对路径 `/workspace/...` 与相对路径属于同一租约空间，只剥绝对形式的全局前缀，
 * 避免把项目内真实的 `workspace/` 子目录误当全局根。
 */
internal fun normalizeWritePath(path: String): String {
    val cleaned = path.trim().replace('\\', '/')
    val rawSegments = cleaned.split('/')
    val effectiveSegments = if (cleaned.startsWith('/') && rawSegments.firstOrNull { it.isNotEmpty() } == "workspace") {
        rawSegments.dropWhile { it.isEmpty() || it == "workspace" }
    } else {
        rawSegments
    }
    val segments = ArrayDeque<String>()
    var escaped = 0
    effectiveSegments.forEach { segment ->
        when {
            segment.isEmpty() || segment == "." -> Unit
            segment == ".." -> if (segments.isEmpty()) escaped++ else segments.removeLast()
            else -> segments.addLast(segment)
        }
    }
    return "../".repeat(escaped) + segments.joinToString("/")
}

/**
 * 是否为整工作区租约。`*` 与 `.` 都表示整个工作区；`.` 归一化后为空串，
 * 空串同样是"工作区根"，不能当成未声明。
 */
internal fun isWholeWorkspaceWritePath(path: String): Boolean = normalizeWritePath(path) in WHOLE_WORKSPACE_SCOPES

internal val WHOLE_WORKSPACE_SCOPES = setOf("*", "")

internal fun writePathsConflict(left: String, right: String): Boolean {
    val a = normalizeWritePath(left)
    val b = normalizeWritePath(right)
    if (a in WHOLE_WORKSPACE_SCOPES || b in WHOLE_WORKSPACE_SCOPES) return true
    return a == b || a.startsWith("$b/") || b.startsWith("$a/")
}
